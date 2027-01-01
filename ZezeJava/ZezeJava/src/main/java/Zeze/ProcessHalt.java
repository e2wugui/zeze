package Zeze;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntConsumer;

import Zeze.Util.Action0;
import Zeze.Util.BootClock;
import org.apache.logging.log4j.LogManager;
import org.jspecify.annotations.Nullable;

/**
 * 范式 D 致命熔断与硬杀控制器：负责不可逆标记污点、有限截止时间内尽力落盘，以及带看门狗兜底的进程立即终止。
 */
final class ProcessHalt {
	/** 最终保存上限，包含在现有权限释放预算内。 */
	static final long HALT_DEADLINE_MS = 30_000;

	private final Application app;
	private volatile IntConsumer haltHandler = Runtime.getRuntime()::halt;
	private volatile boolean customHaltHandler;
	private final AtomicBoolean halted = new AtomicBoolean();
	private volatile boolean fatalStopping;

	ProcessHalt(Application app) {
		this.app = app;
	}

	/** 仅供同 JVM 对抗测试拦截 Runtime.halt；传 null 恢复默认 JVM halt。 */
	void setHaltHandlerForTest(@Nullable IntConsumer handler) {
		if (handler == null) {
			customHaltHandler = false;
			haltHandler = Runtime.getRuntime()::halt;
			halted.set(false);
		} else {
			halted.set(false);
			haltHandler = handler;
			customHaltHandler = true;
		}
	}

	boolean isHalted() {
		return halted.get();
	}

	boolean isFatalStopping() {
		return fatalStopping;
	}

	/**
	 * 范式 D 不可逆立即熔断：生产环境直接 {@link Runtime#halt(int)}（永不正常返回，并发线程全部阻断）；
	 * 测试环境回调已注册拦截器并抛出 {@link Application.LeaseHaltedError} 阻止调用方继续执行。
	 */
	void haltNow(int exitCode, String reason) {
		fatalStopping = true;
		// 必须在长达 200ms 的日志刷盘窗口之前立即将 globalAgent 摘要置为 tainted，阻断一切并发读旁路与刷盘！
		var ga = app.getGlobalAgent();
		if (ga != null)
			ga.markSummaryTainted();
		if (halted.compareAndSet(false, true)) {
			if (!customHaltHandler) {
				try {
					// 兜底硬杀看门狗：防止日志刷盘阻塞磁盘/锁导致 Runtime.halt 被无限推迟。
					// 线程资源耗尽时 watchdog.start() 可能抛 OOM，必须保护在 try 内并由 finally 保证必然 halt。
					try {
						var watchdog = Thread.ofPlatform().daemon(true).name("HaltNowWatchdog").unstarted(() -> {
							try {
								Thread.sleep(200);
							} catch (InterruptedException ignored) {
							}
							Runtime.getRuntime().halt(exitCode);
						});
						watchdog.start();
					} catch (Throwable ignored) {
					}
					try {
						Application.logger.fatal("HALT NOW serverId={} instanceId={} exitCode={} reason={}",
								app.getConfig().getServerId(), app.getInstanceId(), exitCode, reason);
					} catch (Throwable ignored) {
					}
					try {
						LogManager.shutdown();
					} catch (Throwable ignored) {
					}
				} finally {
					Runtime.getRuntime().halt(exitCode);
				}
			} else {
				try {
					Application.logger.fatal("HALT NOW serverId={} instanceId={} exitCode={} reason={}",
							app.getConfig().getServerId(), app.getInstanceId(), exitCode, reason);
				} catch (Throwable ignored) {
				}
				haltHandler.accept(exitCode);
			}
		}
		if (customHaltHandler)
			throw new Application.LeaseHaltedError(exitCode, reason);
		// 生产环境下败者线程绝不允许正常返回越过门禁，挂起直至胜者/看门狗终止进程。
		for (; ; )
			LockSupport.park();
	}

	/**
	 * 在现有 GlobalCoordinator 权限预算内停止提交、排空并重试保存；watchdog 须先于锁与 I/O 启动。
	 * 截止时间固定，不随心跳续期；不发送 NormalClose，由 Reduce 或 GlobalCoordinator 超时回收权限。
	 */
	void haltAfterCheckpoint(int exitCode) {
		long remaining = HALT_DEADLINE_MS;
		var global = app.getGlobalAgent();
		if (global != null) {
			if (global.isAnyLeaseTainted()) {
				haltNow(exitCode, "haltAfterCheckpoint lease already tainted");
				return;
			}
			long deadline = global.getMinLeaseDeadlineBootNanos();
			if (deadline != Long.MAX_VALUE) {
				long nowBoot = BootClock.bootTimeNanos();
				// 严防并发 taint 将 deadline 置为 Long.MIN_VALUE 后减法有符号下溢反转成正数！
				if (deadline == Long.MIN_VALUE || nowBoot >= deadline) {
					remaining = 0L;
				} else {
					long leaseRemainMs = TimeUnit.NANOSECONDS.toMillis(deadline - nowBoot);
					remaining = Math.min(remaining, leaseRemainMs);
				}
			}
		}
		fatalStopping = true;
		// 权限已过期时不得继续保存。
		if (remaining <= 0) {
			haltNow(exitCode, "haltAfterCheckpoint deadline/lease expired");
			return;
		}
		haltWithDeadline(remaining, () -> {
			var cp = app.getCheckpoint();
			if (cp != null)
				cp.saveBeforeFatalExit();
		}, () -> haltNow(exitCode, "haltAfterCheckpoint completed/timeout"));
		// 即使 HaltDeadlineWatchdog 抢先赢得本地 CAS 正处于 200ms 日志刷盘窗口，调用线程也绝不可正常返回
		haltNow(exitCode, "haltAfterCheckpoint ensure non-return");
	}

	/** 主路径尽力保存，独立 watchdog 保证按时终止；CAS 保证终止动作至多执行一次。 */
	static void haltWithDeadline(long deadlineMs, Action0 bestEffort, Runnable halt) {
		var halted = new AtomicBoolean();
		Runnable haltOnce = () -> {
			if (halted.compareAndSet(false, true))
				halt.run();
		};
		var watchdog = Thread.ofPlatform().daemon(true).name("HaltDeadlineWatchdog").unstarted(() -> {
			try {
				Thread.sleep(deadlineMs);
			} catch (InterruptedException ignored) {
				return; // 主路径已先完成终止动作
			}
			haltOnce.run();
		});
		try {
			watchdog.start();
		} catch (Throwable startError) {
			haltOnce.run();
			return;
		}
		try {
			bestEffort.run();
		} catch (Throwable ex) {
			try {
				Application.logger.fatal("haltWithDeadline best effort fail", ex);
			} catch (Throwable ignored) {
			}
		}
		haltOnce.run();
		watchdog.interrupt(); // 主路径已完成终止动作。
	}
}
