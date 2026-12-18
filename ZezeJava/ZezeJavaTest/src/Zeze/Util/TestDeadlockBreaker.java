package Zeze.Util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import Zeze.Util.DeadlockBreaker;
import Zeze.Util.FastLock;
import harness.Fast;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;

/**
 * FND7-70 回归：DeadlockBreaker 对虚拟线程的 FastLock(AQS) 死锁不可见——JDK21 的
 * findDeadlockedThreads 不检测 VT 的 AQS 死锁，ThreadGroup.enumerate 也不含 VT，
 * 而 Task 默认线程池即虚拟线程，检测器对主要保护对象失效。
 * 修复：FastLock 慢路径登记 等待线程→锁（waitingThreads）并维护 owner，
 * DeadlockBreaker 构建 等待者→持有者 等待图找环，报告并打断。
 * 红锚点：修复前 findDeadlockedThreads 对本用例返回 null（JDK21 实测），
 * findLockWaitDeadlockCycles 不存在，死锁不可检测不可打破。
 */
@Fast
public class TestDeadlockBreaker {

	/**
	 * 两个虚拟线程用 FastLock 构造真死锁（各持一把、交叉获取第二把）：
	 * 修复后等待环可检测（含两个VT）、detect() 返回 true、FATAL 报告等待环、
	 * interrupt 打断 lockInterruptibly 等待线程使死锁解除。
	 */
	@Test
	public void testVirtualThreadFastLockDeadlockDetectedAndBroken() throws Exception {
		// appender必须在构造死锁前挂上（30轮压测轮13假红）：findLockWaitDeadlockCycles是
		// 静态全局扫描，同JVM其他测试起的Application周期breaker也能看到本用例的VT环——
		// 若全局breaker先tick，FATAL与interrupt发生在挂appender之前，事后挂appender捕不到
		// 报告（且环已破，本测试的invokeDetect只剩残留monitor死锁daemon可检出）。
		var coreLogger = (Logger)LogManager.getLogger(DeadlockBreaker.class);
		var appender = new RecordingAppender();
		appender.start();
		coreLogger.addAppender(appender);
		try {
			var lockA = new FastLock();
			var lockB = new FastLock();
			var bothHoldFirst = new CountDownLatch(2);
			var interrupted = new AtomicInteger();
			var vt1 = Thread.ofVirtual().name("deadlock-vt1").start(() -> {
				lockA.lock();
				try {
					bothHoldFirst.countDown();
					bothHoldFirst.await();
					lockB.lockInterruptibly(); // 死锁点
					lockB.unlock();
				} catch (InterruptedException e) {
					interrupted.incrementAndGet();
				} finally {
					lockA.unlock();
				}
			});
			var vt2 = Thread.ofVirtual().name("deadlock-vt2").start(() -> {
				lockB.lock();
				try {
					bothHoldFirst.countDown();
					bothHoldFirst.await();
					lockA.lockInterruptibly(); // 死锁点
					lockA.unlock();
				} catch (InterruptedException e) {
					interrupted.incrementAndGet();
				} finally {
					lockB.unlock();
				}
			});
			try {
				assertTrue(bothHoldFirst.await(5, TimeUnit.SECONDS));
				// 其他 Application 的周期探测可能先解环，仅接受包含本对线程的报告。
				if (waitParkedOn(vt1, lockB) && waitParkedOn(vt2, lockA)) {
					var cycles = DeadlockBreaker.findLockWaitDeadlockCycles();
					var cycle = cycles.stream().filter(c -> c.contains(vt1) && c.contains(vt2)).findFirst();
					if (cycle.isPresent())
						assertEquals(2, cycle.get().size());
					else
						assertTrue(appender.reported(vt1, vt2), "目标环未被探测");
				}
				invokeDetect();
				vt1.join(5000);
				vt2.join(5000);
				assertTrue(appender.reported(vt1, vt2), "必须FATAL报告目标等待环");
				assertFalse(vt1.isAlive());
				assertFalse(vt2.isAlive());
				assertTrue(interrupted.get() >= 1, "至少一个线程应经InterruptedException退出");
			} finally {
				vt1.interrupt();
				vt2.interrupt();
				vt1.join(5000);
				vt2.join(5000);
			}
		} finally {
			coreLogger.removeAppender(appender);
			appender.stop();
		}
	}

	/** FastLock owner 维护语义：持锁可见、释放清空（死锁检测等待图的基础）。 */
	@Test
	public void testFastLockOwnerTracking() {
		var lock = new FastLock();
		assertNull(lock.getOwner());
		lock.lock();
		try {
			assertEquals(Thread.currentThread(), lock.getOwner());
		} finally {
			lock.unlock();
		}
		assertNull(lock.getOwner());
	}

	/**
	 * 合法锁链（非环偏序）不得误报：A持L1等L2（B持有）、B持L2等L3（C持有）、C持L3不等待。
	 * A同时持有L1并等待L2，覆盖"同一线程持多把锁"——等待图按等待者→持有者建边，
	 * 每线程出边唯一（同一时刻最多等一把），持有多把锁不产生额外边，链尾无出边即无环。
	 * 全部锁均经快路径无竞争获取（waitingThreads无登记），环检测不得因此漏检或误报。
	 */
	@Test
	public void testLegalLockChainNoFalsePositive() throws Exception {
		var lock1 = new FastLock();
		var lock2 = new FastLock();
		var lock3 = new FastLock();
		var aHolds = new CountDownLatch(1);
		var bHolds = new CountDownLatch(1);
		var cHolds = new CountDownLatch(1);
		var releaseC = new CountDownLatch(1);
		var a = Thread.ofPlatform().daemon().name("deadlock-chain-a").start(() -> {
			lock1.lock(); // 快路径无竞争获取，不上登记表
			try {
				aHolds.countDown();
				bHolds.await();
				lock2.lockInterruptibly(); // 等待B持有的L2
				lock2.unlock();
			} catch (InterruptedException ignored) {
			} finally {
				lock1.unlock();
			}
		});
		var b = Thread.ofPlatform().daemon().name("deadlock-chain-b").start(() -> {
			lock2.lock();
			try {
				bHolds.countDown();
				cHolds.await();
				lock3.lockInterruptibly(); // 等待C持有的L3
				lock3.unlock();
			} catch (InterruptedException ignored) {
			} finally {
				lock2.unlock();
			}
		});
		var c = Thread.ofPlatform().daemon().name("deadlock-chain-c").start(() -> {
			lock3.lock();
			try {
				cHolds.countDown();
				releaseC.await(); // C持有L3且不等待任何FastLock：链尾
			} catch (InterruptedException ignored) {
			} finally {
				lock3.unlock();
			}
		});
		try {
			assertTrue(aHolds.await(5, TimeUnit.SECONDS), "aHolds");
			assertTrue(bHolds.await(5, TimeUnit.SECONDS), "bHolds");
			assertTrue(cHolds.await(5, TimeUnit.SECONDS), "cHolds");
			// 链尾C持L3等releaseC，环不存在、无人打断：链成员不可能提前退出，这里必须严格等到park。
			assertTrue(waitParkedOn(a, lock2), "链成员A必须park在lock2上");
			assertTrue(waitParkedOn(b, lock3), "链成员B必须park在lock3上");
			// 链成形（A→B→C、C无出边）：不得检出任何包含链成员的"环"
			var cycles = DeadlockBreaker.findLockWaitDeadlockCycles();
			for (var cycle : cycles) {
				assertFalse(cycle.contains(a) || cycle.contains(b) || cycle.contains(c),
						"合法锁链（非环偏序）不得误报为死锁环: " + cycle);
			}
		} finally {
			releaseC.countDown(); // 按序解链：C放L3→B得L3放L2→A得L2
			a.join(5000);
			b.join(5000);
			c.join(5000);
		}
		assertFalse(a.isAlive(), "解链后A必须退出");
		assertFalse(b.isAlive(), "解链后B必须退出");
		assertFalse(c.isAlive(), "解链后C必须退出");
	}

	/**
	 * 纯平台线程FastLock环仍由 findDeadlockedThreads 原路径覆盖（VT等待图路径对其
	 * 跳过以避免重复报告的前提）：两平台线程各快路径持一把锁后交叉获取对方锁。
	 */
	@Test
	public void testPlatformFastLockCycleStillDetected() throws Exception {
		var lockA = new FastLock();
		var lockB = new FastLock();
		var bothHoldFirst = new CountDownLatch(2);
		var coreLogger = (Logger)LogManager.getLogger(DeadlockBreaker.class);
		var appender = new RecordingAppender();
		appender.start();
		coreLogger.addAppender(appender);
		var p1 = Thread.ofPlatform().daemon().name("deadlock-pf1").start(() -> {
			lockA.lock(); // 快路径获取（owner已在CAS路径维护，供ownable-synchronizer死锁检测）
			try {
				bothHoldFirst.countDown();
				bothHoldFirst.await();
				lockB.lockInterruptibly(); // 死锁点
				lockB.unlock();
			} catch (InterruptedException ignored) {
			} finally {
				lockA.unlock();
			}
		});
		var p2 = Thread.ofPlatform().daemon().name("deadlock-pf2").start(() -> {
			lockB.lock();
			try {
				bothHoldFirst.countDown();
				bothHoldFirst.await();
				lockA.lockInterruptibly(); // 死锁点
				lockA.unlock();
			} catch (InterruptedException ignored) {
			} finally {
				lockB.unlock();
			}
		});
		try {
			assertTrue(bothHoldFirst.await(5, TimeUnit.SECONDS));
			if (waitParkedOn(p1, lockB) && waitParkedOn(p2, lockA))
				invokeDetect();
			assertTrue(appender.reported(p1, p2), "未报告目标平台线程环");
		} finally {
			coreLogger.removeAppender(appender);
			appender.stop();
			p1.interrupt(); // 无论断言结果，打破环防挂死
			p2.interrupt();
			p1.join(5000);
			p2.join(5000);
		}
		assertFalse(p1.isAlive());
		assertFalse(p2.isAlive());
	}

	/** 最小录制appender：捕获指定logger的事件供断言（log4j-core不带test appender）。 */
	private static final class RecordingAppender extends AbstractAppender {
		private final List<LogEvent> events = new CopyOnWriteArrayList<>();

		boolean reported(Thread first, Thread second) {
			return events.stream().filter(e -> e.getLevel() == Level.FATAL)
					.map(e -> e.getMessage().getFormattedMessage())
					.anyMatch(msg -> msg.contains("cycle:") && msg.contains(first.getName())
							&& msg.contains(second.getName()));
		}

		private RecordingAppender() {
			super("deadlock-recorder", null, null, true, Property.EMPTY_ARRAY);
		}

		@Override
		public void append(LogEvent event) {
			events.add(event.toImmutable());
		}
	}

	/** detect()是实例私有方法且不使用Application，反射调用以验证集成路径。 */
	@SuppressWarnings("DataFlowIssue") // 此 helper 仅反射调用不使用 Application 的 detect。
	static boolean invokeDetect() throws Exception {
		var breaker = new DeadlockBreaker(null); // detect()不使用zeze，仅为构造
		var method = DeadlockBreaker.class.getDeclaredMethod("detect");
		method.setAccessible(true);
		return (Boolean)method.invoke(breaker);
	}

	/**
	 * 等待线程park到指定FastLock上（AQS以synchronizer自身为park的blocker）。
	 * 返回false=线程在观察窗内终止：环被全局周期breaker抢先interrupt的逃生形态（合法）；
	 * 5s既未park也未终止同样返回false，由调用方按其可达形态选择断言或容错。
	 */
	private static boolean waitParkedOn(Thread t, FastLock lock) throws InterruptedException {
		for (int i = 0; i < 500; i++) {
			if (LockSupport.getBlocker(t) == lock)
				return true;
			if (!t.isAlive())
				return false;
			Thread.sleep(10);
		}
		return false;
	}
}
