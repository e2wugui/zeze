package Zeze.Dbh2;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Config;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestIdleReclaimCancellation {
	private static final String RAFT = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19681" ProxyHost="127.0.0.1" ProxyPort="19691"/>
				<node Host="127.0.0.1" Port="19682" ProxyHost="127.0.0.1" ProxyPort="19692"/>
				<node Host="127.0.0.1" Port="19683" ProxyHost="127.0.0.1" ProxyPort="19693"/>
			</raft>
			""";

	private static void reclaimNow(BucketClientPool pool) throws Exception {
		var reclaim = BucketClientPool.class.getDeclaredMethod("reclaimIdleAgents");
		reclaim.setAccessible(true);
		reclaim.invoke(pool);
	}

	@Test
	void activeAgentsSkipRouteScan() throws Exception {
		Task.tryInitThreadPool();
		var scans = new AtomicInteger();
		var pool = new BucketClientPool(new Dbh2Config(), Long.MAX_VALUE, () -> {
			scans.incrementAndGet();
			return Set.of();
		});
		pool.start();
		try {
			var agent = pool.openBucket(RAFT);
			reclaimNow(pool);
			assertEquals(0, scans.get());
			assertSame(agent, pool.openBucket(RAFT));
		} finally {
			pool.stop();
		}
	}

	@Test
	void idleAgentRechecksCurrentRoutesBeforeClosing() throws Exception {
		Task.tryInitThreadPool();
		var scans = new AtomicInteger();
		// 第一轮已在主路由，第二轮只在二次检查时重新进入主路由，第三轮始终不在。
		var pool = new BucketClientPool(new Dbh2Config(), 0L, () -> switch (scans.incrementAndGet()) {
			case 1, 3 -> Set.of(RAFT);
			default -> Set.of();
		});
		pool.start();
		try {
			var agent = pool.openBucket(RAFT);
			reclaimNow(pool);
			assertEquals(1, scans.get());
			assertSame(agent, pool.openBucket(RAFT));
			reclaimNow(pool);
			assertEquals(3, scans.get());
			assertSame(agent, pool.openBucket(RAFT));
			reclaimNow(pool);
			assertEquals(5, scans.get());
			assertNotSame(agent, pool.openBucket(RAFT));
		} finally {
			pool.stop();
		}
	}

	private static void checkCancellation(Path home, boolean ownManagerLock) throws Exception {
		Task.tryInitThreadPool();
		// Remote mode creates neither a local CommitRocks database nor a network listener.
		var manager = new Dbh2AgentManager(Config.load(Dbh2AgentStubSupport.writeRemoteCommitConfig(home).toString()));
		var poolField = Dbh2AgentManager.class.getDeclaredField("bucketPool");
		poolField.setAccessible(true);
		var pool = (BucketClientPool)poolField.get(manager);
		var reclaim = BucketClientPool.class.getDeclaredMethod("reclaimIdleAgents");
		reclaim.setAccessible(true);
		var entered = new CountDownLatch(1);
		var finished = new CountDownLatch(1);
		var canceled = new CountDownLatch(1);
		var failure = new AtomicReference<@Nullable Throwable>();
		if (ownManagerLock)
			pool.lock();
		var timer = TaskSpec.ofAction(() -> {
			entered.countDown();
			try {
				reclaim.invoke(pool);
			} catch (Throwable e) {
				failure.set(e);
			} finally {
				finished.countDown();
			}
		}).schedulePeriodNow(0, 60_000);
		var cancelThread = Thread.ofVirtual().unstarted(() -> {
			timer.cancel(false);
			canceled.countDown();
		});
		try {
			assertTrue(entered.await(5, TimeUnit.SECONDS));
			cancelThread.start();
			assertTrue(canceled.await(1, TimeUnit.SECONDS),
					"pool stop must be able to join idle reclaim while owning its mutex");
		} finally {
			if (ownManagerLock)
				pool.unlock();
			timer.cancel(false);
			cancelThread.join(10_000);
			assertFalse(cancelThread.isAlive(), "cancellation thread must be drained");
			assertTrue(finished.await(10, TimeUnit.SECONDS), "reclaim body must be drained");
			manager.stop();
		}
		assertNull(failure.get());
	}

	@Test
	public void cancellationCompletesWhileStopOwnsManagerMutex(@TempDir Path home) throws Exception {
		checkCancellation(home, true);
	}

	@Test
	public void cancellationCompletesWhenManagerMutexIsAvailable(@TempDir Path home) throws Exception {
		checkCancellation(home, false);
	}

	@Test
	public void concurrentColdOpenAndIdleReclaimNeverTriggerDuplicateAgentNode() throws Exception {
		Task.tryInitThreadPool();
		var raftString = RAFT;
		var pool = new BucketClientPool(new Dbh2Config(), 1L);
		pool.start();
		try {
			// 1. 8 线程并发冷启同一 raftString：按桶单飞，严禁撞上 ProxyAgent.addAgent duplicate agent node
			int threads = 8;
			var ready = new CountDownLatch(threads);
			var go = new CountDownLatch(1);
			var done = new CountDownLatch(threads);
			var results = new Dbh2Agent[threads];
			var error = new AtomicReference<@Nullable Throwable>();
			for (int i = 0; i < threads; ++i) {
				final int idx = i;
				new Thread(() -> {
					ready.countDown();
					try {
						go.await(5, TimeUnit.SECONDS);
						results[idx] = pool.openBucket(raftString);
					} catch (Throwable ex) {
						error.compareAndSet(null, ex);
					} finally {
						done.countDown();
					}
				}, "cold-open-" + idx).start();
			}
			assertTrue(ready.await(5, TimeUnit.SECONDS));
			go.countDown();
			assertTrue(done.await(15, TimeUnit.SECONDS));
			assertNull(error.get(), "并发冷启同桶绝不得抛出 duplicate agent node");
			assertNotNull(results[0]);
			for (int i = 1; i < threads; ++i)
				assertSame(results[0], results[i], "同桶并发冷启必须共享同一 Dbh2Agent 实例");

			// 2. 闲置回收与重建交错：reclaimIdleAgents 持 keyLock 完成 close() 后，重建成功且不报 duplicate agent node
			Thread.sleep(20);
			reclaimNow(pool);
			var reopened = pool.openBucket(raftString);
			assertNotNull(reopened);
			assertNotSame(results[0], reopened, "闲置回收后再次打开应重建新实例且无节点冲突");
		} finally {
			pool.stop();
		}
	}
}
