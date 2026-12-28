package Zeze.Services;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.Future;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Util.Action1;
import Zeze.Util.BootClock;
import Zeze.Util.FastLock;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.ShutdownHook;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 看门狗守护进程：监管一个子进程（游戏服务器），经 UDP 接收子进程注册和
 * 活跃时间戳，超时发送 Release 或销毁子进程并重启；收到死锁报告立即销毁重启。
 */
public class Daemon {
	public static final String propertyNamePort = "Zeze.ProcessDaemon.Port";
	public static final String propertyNameInstanceId = "Zeze.ProcessDaemon.InstanceId";
	public static final String propertyNameExitedInstanceId = "Zeze.ProcessDaemon.ExitedInstanceId";
	public static final String propertyNameClearInUse = "Zeze.Database.ClearInUse";
	private static final Logger logger = LogManager.getLogger(Daemon.class);

	// 按 serverId 记录 Monitor，支持一个 Daemon 监管多个 Server。
	private static final LongConcurrentHashMap<Monitor> monitors = new LongConcurrentHashMap<>();
	private static @Nullable DatagramSocket udpSocket;
	private static volatile @Nullable Process subprocess;
	private static long childInstanceId; // 主循环使用，每次启动子进程前更新。

	private static final LongConcurrentHashMap<PendingPacket> pendings = new LongConcurrentHashMap<>();
	private static final FastLock pendingsLock = new FastLock();
	private static volatile @Nullable Future<?> timer;

	public static long getLongProperty(String name, long def) {
		var p = System.getProperty(name);
		return p != null && !p.isBlank() ? Long.parseLong(p) : def;
	}

	public static void main(String[] args) throws Exception {
		if (args.length < 1) {
			System.err.println("usage: Daemon <java-executable> [jvm-args ...] <main-class> [args...]");
			return;
		}
		udpSocket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
		udpSocket.setSoTimeout(200);
		var minAliveTime = getLongProperty("MinAliveTime", 30 * 60 * 1000);

		try {
			var restart = false;
			var instanceIds = new SecureRandom();
			long exitedInstanceId = 0L;
			while (true) {
				var command = new ArrayList<String>();
				Collections.addAll(command, args);
				if (restart)
					command.add(1, "-D" + propertyNameClearInUse + "=true");
				if (exitedInstanceId != 0L)
					command.add(1, "-D" + propertyNameExitedInstanceId + "=" + exitedInstanceId);
				command.add(1, "-D" + propertyNamePort + "=" + udpSocket.getLocalPort());

				do
					childInstanceId = instanceIds.nextLong();
				while (childInstanceId == 0);
				command.add(1, "-D" + propertyNameInstanceId + "=" + childInstanceId);

				var pb = new ProcessBuilder(command);
				pb.inheritIO();

				subprocess = pb.start();
				var startBootMs = BootClock.bootTimeMillis();
				var exitCode = mainRun();
				// Monitor 是非 daemon 线程，正常退出也须停止。
				joinMonitors();
				// 此时子进程已通过 waitFor 确认退出，记录为下次重启的死亡证明。
				exitedInstanceId = childInstanceId;
				if (exitCode == 0)
					break;
				logger.warn("Subprocess Restart! ExitCode={}", exitCode);
				if (BootClock.bootTimeMillis() - startBootMs < minAliveTime) {
					logger.fatal("subprocess alive too short: {}", minAliveTime);
					break;
				}
				restart = true;
			}
		} catch (Throwable ex) {
			logger.error("Daemon.main", ex);
		} finally {
			// 守护进程退出前限时等待子进程，超时强杀。
			var subprocess = Daemon.subprocess;
			if (subprocess != null) {
				subprocess.destroy();
				reapDiagnosticProcess(subprocess);
			}
		}
	}

	private static int mainRun() {
		var socket = udpSocket;
		if (socket == null)
			throw new IllegalStateException("Daemon udpSocket is not initialized");
		while (true) {
			try {
				// 轮询：等待Global配置以及等待子进程退出。
				Command cmd = null;
				try {
					cmd = receiveCommand(socket);
				} catch (SocketTimeoutException ex) {
					// 超时后检查子进程状态。
				} catch (Throwable ex) {
					// 坏报文仅丢弃，避免输入错误终止守护进程。
					logger.error("Daemon.receiveCommand bad packet", ex);
				}
				if (cmd instanceof ServerCommand serverCommand)
					handleServerCommand(serverCommand, socket);
				// Monitor 可能已销毁并清空子进程引用，返回非零以触发重启。
				var subprocess = Daemon.subprocess;
				if (subprocess == null || subprocess.waitFor(0, TimeUnit.MILLISECONDS))
					return subprocess != null ? subprocess.exitValue() : 1;
			} catch (Throwable ex) {
				logger.fatal("Daemon.mainRun", ex);
				fatalExit();
				return -1;
			}
		}
	}

	private static void handleServerCommand(ServerCommand cmd, DatagramSocket socket) throws InterruptedException {
		if (cmd.instanceId == 0 || cmd.instanceId != childInstanceId)
			return;
		var peer = cmd.peer;
		if (peer == null)
			throw new IllegalStateException("Daemon command peer is null: " + cmd.command());
		var monitor = monitors.get(cmd.serverId);
		if (cmd instanceof Register reg) {
			if (reg.globalCount <= 0 || reg.globalCount > 1024) {
				reply(socket, peer, reg, 2);
				return;
			}
			if (monitor == null) {
				monitor = new Monitor(reg, peer, socket);
				monitors.put(reg.serverId, monitor);
				monitor.start();
			} else if (!monitor.peerSocketAddress.equals(peer) || reg.globalCount != monitor.slots.length()) {
				reply(socket, peer, reg, 1);
				return;
			}
			// 重发注册只补应答，不能清空现有状态或恢复已注销的监管。
			reply(socket, peer, reg, 0);
			return;
		}

		// GlobalOn 可能先于 Register 到达。此时由原请求重发机制补发 GlobalOn。
		if (monitor == null || !monitor.peerSocketAddress.equals(peer))
			return;
		if (cmd instanceof Unregister) {
			reply(socket, peer, cmd, monitor.unregister() ? 0 : 1);
			return;
		}
		if (monitor.unregistered)
			return;

		if (cmd instanceof GlobalOn on) {
			if (!monitor.validIndex(on.globalIndex) || on.activeTime <= 0) {
				reply(socket, peer, on, 2);
				return;
			}
			monitor.configure(on);
			reply(socket, peer, on, 0);
		} else if (cmd instanceof ActiveTime report) {
			if (monitor.validIndex(report.globalIndex))
				monitor.report(report);
		} else if (cmd instanceof DeadlockReport) {
			logger.warn("deadlock report");
			destroySubprocess();
		}
	}

	private static void reply(DatagramSocket socket, SocketAddress peer, ServerCommand request, int code) {
		try {
			sendCommand(socket, peer,
					new CommonResult(request.reliableSerialNo, request.instanceId, code));
		} catch (IOException e) {
			// 请求会重发，单次应答失败不影响守护循环。
			logger.warn("Daemon command reply failed, command={}", request.command(), e);
		}
	}

	private static void fatalExit() {
		var subprocess = Daemon.subprocess;
		if (subprocess != null) {
			subprocess.destroy();
			reapDiagnosticProcess(subprocess);
		}
		LogManager.shutdown();
		Runtime.getRuntime().halt(-1);
	}

	private static void joinMonitors() throws InterruptedException {
		for (var monitor : monitors)
			monitor.stopAndJoin();
		monitors.clear();
	}

	// Daemon.class 仅仲裁销毁，进程确认终止后才清空引用，防止提前重启。
	// 诊断、销毁和 join 须在锁外执行，避免 join 等待正在争用此锁的 Monitor。
	private static void destroySubprocess() throws InterruptedException {
		destroySubprocess(false);
	}

	private static void destroySubprocess(boolean authorityExpired) throws InterruptedException {
		destroySubprocess(authorityExpired, pid -> captureJstack(pid, Path.of("")));
	}

	static void destroySubprocess(boolean authorityExpired, Action1<Long> diagnostic) throws InterruptedException {
		Process p;
		boolean alreadyDestroying;
		synchronized (Daemon.class) {
			p = subprocess;
			if (p == null)
				return;
			alreadyDestroying = destroyingSubprocess;
			destroyingSubprocess = true;
		}
		if (alreadyDestroying) {
			// 普通销毁可能仍在采集诊断或等待优雅退出。权限到期必须立即强杀，
			// 原销毁调用继续负责确认退出和清理子进程引用。
			if (authorityExpired)
				p.destroyForcibly();
			return;
		}
		try {
			// 权限过期后直接强杀，诊断和优雅退出不得延长保存窗口。
			if (!authorityExpired) try {
				diagnostic.run(p.pid());
			} catch (Exception ex) {
				logger.error("", ex);
			}
			if (authorityExpired)
				p.destroyForcibly();
			else
				p.destroy();
			if (!p.waitFor(30, TimeUnit.SECONDS)) {
				p.destroyForcibly();
				if (!p.waitFor(30, TimeUnit.SECONDS))
					throw new IllegalStateException("subprocess did not terminate: " + p.pid());
			}
			synchronized (Daemon.class) {
				if (subprocess == p)
					subprocess = null;
			}
			// 由主循环统一停止并等待本代 Monitor。销毁可能由 Monitor 发起，
			// 此处等待其他 Monitor 会与主循环并发清理同一批资源。
		} finally {
			synchronized (Daemon.class) {
				destroyingSubprocess = false;
			}
		}
	}

	private static boolean destroyingSubprocess; // Daemon.class守护

	static void captureJstack(long pid, Path directory) throws IOException {
		var cmd = new String[]{"jstack", "-e", "-l", Long.toString(pid)};
		captureDiagnostic(cmd, directory.resolve("jstack." + pid), 30_000);
	}

	static void captureDiagnostic(String[] command, Path output, long timeoutMillis) throws IOException {
		// 诊断输出直接写文件，避免等待管道 EOF 阻塞超时收尾。
		var process = new ProcessBuilder(command).redirectErrorStream(true)
				.redirectOutput(output.toFile()).start();
		reapDiagnosticProcess(process, timeoutMillis);
	}

	/** 限时等待诊断进程，超时或中断时强杀，保留中断标志。 */
	private static void reapDiagnosticProcess(Process process) {
		reapDiagnosticProcess(process, 30_000);
	}

	static void reapDiagnosticProcess(Process process, long timeoutMillis) {
		boolean interrupted = false;
		try {
			try {
				if (process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS))
					return;
			} catch (InterruptedException e) {
				interrupted = true;
			}
			// destroyForcibly 返回时子进程可能仍持有重定向句柄。重复中断不能续期。
			process.destroyForcibly();
			long remaining = TimeUnit.SECONDS.toNanos(2);
			long deadline = System.nanoTime() + remaining;
			while (remaining > 0) {
				try {
					if (process.waitFor(remaining, TimeUnit.NANOSECONDS))
						return;
					break;
				} catch (InterruptedException e) {
					interrupted = true;
					remaining = deadline - System.nanoTime();
				}
			}
			logger.warn("process exit not confirmed after forced termination: {}", process);
		} finally {
			if (interrupted)
				Thread.currentThread().interrupt();
		}
	}

	private static final class PendingPacket {
		public final DatagramSocket socket;
		public final DatagramPacket packet;
		public final long instanceId;
		public long sendTime = System.currentTimeMillis();

		public PendingPacket(DatagramSocket socket, DatagramPacket packet, long instanceId) {
			this.socket = socket;
			this.packet = packet;
			this.instanceId = instanceId;
		}
	}

	public static void sendCommand(DatagramSocket socket, SocketAddress peer, Command cmd) throws IOException {
		var p = encodeCommand(peer, cmd);
		if (cmd.isRequest()) {
			if (pendings.putIfAbsent(cmd.reliableSerialNo, new PendingPacket(socket, p, ((ServerCommand)cmd).instanceId)) != null)
				throw new IllegalStateException("Duplicate ReliableSerialNo=" + cmd.reliableSerialNo);

			if (timer == null) {
				pendingsLock.lock();
				try {
					if (timer == null) {
						var scheduled = TaskSpec.ofAction(() -> {
							var now = System.currentTimeMillis();
							for (var it = pendings.entryIterator(); it.moveToNext(); ) {
								var pending = it.value();
								if (now - pending.sendTime > 1000) {
									pending.sendTime = now;
									try {
										pending.socket.send(pending.packet);
									} catch (IOException e) {
									// 发送失败后移除待重发项，避免对已关闭 socket 无限重试。
										pendings.remove(it.key());
									}
								}
							}
						}).schedulePeriodNow(1000, 1000);
						timer = scheduled;
						ShutdownHook.add(() -> scheduled.cancel(false));
					}
				} finally {
					pendingsLock.unlock();
				}
			}
		}
		socket.send(p);
	}

	/** 由调用者负责重发和校验应答。 */
	public static void sendCommandOnce(DatagramSocket socket, SocketAddress peer, Command cmd) throws IOException {
		socket.send(encodeCommand(peer, cmd));
	}

	private static DatagramPacket encodeCommand(SocketAddress peer, Command cmd) {
		var bb = ByteBuffer.Allocate(5);
		bb.WriteInt(cmd.command());
		cmd.encode(bb);
		return new DatagramPacket(bb.Bytes, 0, bb.WriteIndex, peer);
	}

	public static Command receiveCommand(DatagramSocket socket) throws IOException {
		var buf = new byte[1024];
		var p = new DatagramPacket(buf, buf.length);
		socket.receive(p);
		var bb = ByteBuffer.Wrap(buf, p.getLength());
		var c = bb.ReadInt();
		Command cmd;
		//noinspection EnhancedSwitchMigration
		switch (c) {
		case Register.Command:
			cmd = new Register(bb, p.getSocketAddress());
			break;
		case CommonResult.Command:
			cmd = new CommonResult(bb, p.getSocketAddress());
			break;
		case GlobalOn.Command:
			cmd = new GlobalOn(bb, p.getSocketAddress());
			break;
		case Release.Command:
			cmd = new Release(bb, p.getSocketAddress());
			break;
		case ActiveTime.Command:
			cmd = new ActiveTime(bb, p.getSocketAddress());
			break;
		case Unregister.Command:
			cmd = new Unregister(bb, p.getSocketAddress());
			break;
		case DeadlockReport.Command:
			cmd = new DeadlockReport(bb, p.getSocketAddress());
			break;
		default:
			throw new UnsupportedOperationException("Unknown Command =" + c);
		}
		if (!bb.isEmpty())
			throw new IOException("Trailing bytes in Daemon command " + c);
		if (cmd instanceof CommonResult result && cmd.reliableSerialNo != 0) {
			var pending = pendings.get(cmd.reliableSerialNo);
			if (pending != null && pending.socket == socket
					&& pending.instanceId == result.instanceId
					&& pending.packet.getSocketAddress().equals(cmd.peer))
				pendings.remove(cmd.reliableSerialNo, pending);
		}
		return cmd;
	}

	private static class Monitor extends Thread {
		// activeTime 保留子进程上报的墙钟时间戳用于单调前进判定；lastReportBootMs 以 BootClock 单调计时免疫 NTP 跳变
		private record Slot(@Nullable AchillesHeelConfig config, long activeTime, long lastReportBootMs, long configSerial) {
		}

		private final SocketAddress peerSocketAddress;
		private final DatagramSocket socket;
		private final long instanceId;
		private final AtomicReferenceArray<@Nullable Slot> slots;
		// 锚定一次墙钟与 BootClock 差值，避免运行期 NTP 前后跳变污染 estimateBootMs 计算
		private final long bootToWallBaseMs = System.currentTimeMillis() - BootClock.bootTimeMillis();
		private volatile boolean unregistered;
		// 停机只唤醒巡检间隔，不中断正在执行的检查或清理。
		private final CountDownLatch stopped = new CountDownLatch(1);
		private boolean expiring; // 在 Monitor 锁下与注销决定强杀先后。

		public Monitor(Register reg, SocketAddress peer, DatagramSocket socket) {
			peerSocketAddress = peer;
			this.socket = socket;
			instanceId = reg.instanceId;
			slots = new AtomicReferenceArray<>(reg.globalCount);
		}

		public boolean validIndex(int index) {
			return index >= 0 && index < slots.length();
		}

		private long estimateBootMs(long reportedWallMs) {
			long nowBootMs = BootClock.bootTimeMillis();
			long syntheticNowWallMs = bootToWallBaseMs + nowBootMs;
			long elapsedMs = Math.max(0L, syntheticNowWallMs - reportedWallMs);
			return nowBootMs - elapsedMs;
		}

		// 只有接收循环写入，Monitor 读取配置与时间戳的一致快照。
		public synchronized void configure(GlobalOn on) {
			var slot = slots.get(on.globalIndex);
			if (slot == null || on.reliableSerialNo > slot.configSerial) {
				long activeTime;
				long bootMs;
				if (slot == null || on.activeTime > slot.activeTime) {
					activeTime = on.activeTime;
					bootMs = estimateBootMs(on.activeTime);
				} else {
					activeTime = slot.activeTime;
					bootMs = slot.lastReportBootMs;
				}
				slots.set(on.globalIndex, new Slot(on.globalConfig, activeTime, bootMs, on.reliableSerialNo));
			}
		}

		public synchronized void report(ActiveTime report) {
			var slot = slots.get(report.globalIndex);
			if (slot == null) {
				if (report.activeTime > 0)
					slots.set(report.globalIndex, new Slot(null, report.activeTime, estimateBootMs(report.activeTime), 0));
			} else if (report.activeTime > slot.activeTime) {
				long nowBootMs = BootClock.bootTimeMillis();
				long bootMs = Math.max(slot.lastReportBootMs, Math.min(nowBootMs, estimateBootMs(report.activeTime)));
				slots.set(report.globalIndex, new Slot(slot.config, report.activeTime, bootMs, slot.configSerial));
			}
		}

		public synchronized boolean unregister() {
			if (expiring)
				return false;
			unregistered = true;
			stopped.countDown();
			return true;
		}

		private synchronized @Nullable Slot beginExpiration(int index, long nowBootMs) {
			var slot = slots.get(index);
			if (unregistered || slot == null || slot.config == null
					|| nowBootMs - slot.lastReportBootMs <= slot.config.serverReleaseTimeout)
				return null;
			expiring = true;
			return slot;
		}

		@Override
		public void run() {
			try {
				while (stopped.getCount() != 0) {
					BootClock.refreshBootOffset();
					var nowBootMs = BootClock.bootTimeMillis();
					for (int i = 0; i < slots.length() && !unregistered; i++) {
						var slot = slots.get(i);
						if (slot == null || slot.config == null)
							continue;
						var idle = nowBootMs - slot.lastReportBootMs;
						if (idle > slot.config.serverReleaseTimeout) {
							var expired = beginExpiration(i, nowBootMs);
							if (expired == null || expired.config == null)
								continue;
							logger.info("destroySubprocess bootIdleMs={} > {} (activeTime={})",
									nowBootMs - expired.lastReportBootMs, expired.config.serverReleaseTimeout,
									expired.activeTime);
							destroySubprocess(true);
							return;
						}
						if (idle > slot.config.serverDaemonTimeout) {
							logger.info("sendCommand Release-{} bootIdleMs={} > {}", i, idle,
									slot.config.serverDaemonTimeout);
							try {
								sendCommand(socket, peerSocketAddress,
										new Release(instanceId, i));
							} catch (IOException e) {
								logger.warn("sendCommand Release-{} failed, skip this round.", i, e);
							}
						}
					}
					stopped.await(1, TimeUnit.SECONDS);
				}
			} catch (Throwable ex) {
				logger.fatal("Monitor.run", ex);
				fatalExit();
			}
		}

		public void stopAndJoin() throws InterruptedException {
			stopped.countDown();
			join();
		}
	}

	public static abstract class Command implements Serializable {
		private static final AtomicLong seed = new AtomicLong();

		public @Nullable SocketAddress peer;
		public long reliableSerialNo;
		private boolean isRequest;

		public abstract int command();

		public boolean isRequest() {
			return isRequest;
		}

		protected void setReliableSerialNo() {
			reliableSerialNo = nextSerialNo();
			isRequest = true;
		}

		protected static long nextSerialNo() {
			long serialNo;
			do
				serialNo = seed.incrementAndGet();
			while (serialNo == 0);
			return serialNo;
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteLong(reliableSerialNo);
		}

		@Override
		public void decode(IByteBuffer bb) {
			reliableSerialNo = bb.ReadLong();
		}
	}

	// 仅传递监控所需的超时参数。
	public static class AchillesHeelConfig implements Serializable {
		public int serverDaemonTimeout;
		public int serverReleaseTimeout;

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteInt(serverDaemonTimeout);
			bb.WriteInt(serverReleaseTimeout);
		}

		@Override
		public void decode(IByteBuffer bb) {
			serverDaemonTimeout = bb.ReadInt();
			serverReleaseTimeout = bb.ReadInt();
		}
	}

	private abstract static class InstanceCommand extends Command {
		public long instanceId;

		@Override
		public void encode(ByteBuffer bb) {
			super.encode(bb);
			bb.WriteLong8(instanceId);
		}

		@Override
		public void decode(IByteBuffer bb) {
			super.decode(bb);
			instanceId = bb.ReadLong8();
		}
	}

	private abstract static class ServerCommand extends InstanceCommand {
		public int serverId;

		@Override
		public void encode(ByteBuffer bb) {
			super.encode(bb);
			bb.WriteInt(serverId);
		}

		@Override
		public void decode(IByteBuffer bb) {
			super.decode(bb);
			serverId = bb.ReadInt();
		}
	}

	public static class Register extends ServerCommand {
		public static final int Command = 0;
		public int globalCount;

		public Register(long instanceId, int serverId, int globalCount) {
			this.instanceId = instanceId;
			this.serverId = serverId;
			this.globalCount = globalCount;
			setReliableSerialNo();
		}

		public Register(ByteBuffer bb, SocketAddress peer) {
			decode(bb);
			this.peer = peer;
		}

		@Override
		public int command() {
			return Command;
		}

		@Override
		public void encode(ByteBuffer bb) {
			super.encode(bb);
			bb.WriteInt(globalCount);
		}

		@Override
		public void decode(IByteBuffer bb) {
			super.decode(bb);
			globalCount = bb.ReadInt();
		}
	}

	public static class GlobalOn extends ServerCommand {
		public static final int Command = 1;
		public int globalIndex;
		public long activeTime;
		public final AchillesHeelConfig globalConfig = new AchillesHeelConfig();

		public GlobalOn(long instanceId, int serverId, int index, long activeTime, int server, int release) {
			this.instanceId = instanceId;
			this.serverId = serverId;
			globalIndex = index;
			this.activeTime = activeTime;
			globalConfig.serverDaemonTimeout = server;
			globalConfig.serverReleaseTimeout = release;
			setReliableSerialNo();
		}

		public GlobalOn(ByteBuffer bb, SocketAddress peer) {
			decode(bb);
			this.peer = peer;
		}

		@Override
		public int command() {
			return Command;
		}

		@Override
		public void encode(ByteBuffer bb) {
			super.encode(bb);
			bb.WriteInt(globalIndex);
			bb.WriteLong8(activeTime);
			globalConfig.encode(bb);
		}

		@Override
		public void decode(IByteBuffer bb) {
			super.decode(bb);
			globalIndex = bb.ReadInt();
			activeTime = bb.ReadLong8();
			globalConfig.decode(bb);
		}
	}

	public static class CommonResult extends InstanceCommand {
		public static final int Command = 2;

		public int code;

		public CommonResult(long serial, long instanceId, int code) {
			reliableSerialNo = serial;
			this.instanceId = instanceId;
			this.code = code;
		}

		public CommonResult(ByteBuffer bb, SocketAddress peer) {
			this.decode(bb);
			this.peer = peer;
		}

		@Override
		public int command() {
			return Command;
		}

		@Override
		public void encode(ByteBuffer bb) {
			super.encode(bb);
			bb.WriteInt(code);
		}

		@Override
		public void decode(IByteBuffer bb) {
			super.decode(bb);
			code = bb.ReadInt();
		}
	}

	public static class Release extends InstanceCommand {
		public static final int Command = 3;

		public int globalIndex;

		public Release(long instanceId, int index) {
			this.instanceId = instanceId;
			globalIndex = index;
		}

		public Release(ByteBuffer bb, SocketAddress peer) {
			this.decode(bb);
			this.peer = peer;
		}

		@Override
		public int command() {
			return Command;
		}

		@Override
		public void encode(ByteBuffer bb) {
			super.encode(bb);
			bb.WriteInt(globalIndex);
		}

		@Override
		public void decode(IByteBuffer bb) {
			super.decode(bb);
			globalIndex = bb.ReadInt();
		}
	}

	public static class DeadlockReport extends ServerCommand {
		public static final int Command = 4;

		public DeadlockReport(long instanceId, int serverId) {
			this.instanceId = instanceId;
			this.serverId = serverId;
		}

		public DeadlockReport(ByteBuffer bb, SocketAddress peer) {
			decode(bb);
			this.peer = peer;
		}

		@Override
		public int command() {
			return Command;
		}
	}

	public static class ActiveTime extends ServerCommand {
		public static final int Command = 5;
		public int globalIndex;
		public long activeTime;

		public ActiveTime(long instanceId, int serverId, int globalIndex, long activeTime) {
			this.instanceId = instanceId;
			this.serverId = serverId;
			this.globalIndex = globalIndex;
			this.activeTime = activeTime;
		}

		public ActiveTime(ByteBuffer bb, SocketAddress peer) {
			decode(bb);
			this.peer = peer;
		}

		@Override
		public int command() {
			return Command;
		}

		@Override
		public void encode(ByteBuffer bb) {
			super.encode(bb);
			bb.WriteInt(globalIndex);
			bb.WriteLong8(activeTime);
		}

		@Override
		public void decode(IByteBuffer bb) {
			super.decode(bb);
			globalIndex = bb.ReadInt();
			activeTime = bb.ReadLong8();
		}
	}

	public static class Unregister extends ServerCommand {
		public static final int Command = 6;

		public Unregister(long instanceId, int serverId) {
			this.instanceId = instanceId;
			this.serverId = serverId;
			// 停机调用方有界重发并等待应答，避免依赖业务调度器。
			reliableSerialNo = nextSerialNo();
		}

		public Unregister(ByteBuffer bb, SocketAddress peer) {
			decode(bb);
			this.peer = peer;
		}

		@Override
		public int command() {
			return Command;
		}
	}

}
