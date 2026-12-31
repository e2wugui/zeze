package Zeze.Transaction;

import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Config;
import Zeze.Util.BootClock;
import harness.Fast;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestClusterLeaseGuard {
	@Test
	void recheckRenewalUnderAgentLockBeforeHalting() throws Exception {
		var config = new Config();
		config.setNoDatabase(true);
		config.setServiceManager("disable");
		var app = new Application("LeaseRecheck", config);
		var halt = new AtomicInteger();
		app.setHaltHandlerForTest(halt::set);
		var guard = new ClusterLeaseGuard("test");
		var agent = new GlobalAgentBase(app) {
			@Override
			public void keepAlive() {
			}
		};
		GlobalAgentBase[] agents = {agent};
		try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<?> check;
			agent.lock();
			try {
				agent.leaseState = GlobalAgent.LeaseState.ACTIVE;
				agent.leaseDeadlineBootNanos = 1;
				guard.recompute(agents);
				check = workers.submit(() -> guard.assertAllLeasesValidOrHalt(app, agents));
				long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (!agent.hasQueuedThreads()) {
					assertTrue(System.nanoTime() < until && !check.isDone());
					Thread.sleep(1);
				}
				// 续租在锁内完成，故意延迟摘要发布。
				agent.renewLeaseLocked(BootClock.bootTimeNanos());
			} finally {
				agent.unlock();
			}
			check.get(5, TimeUnit.SECONDS);
			assertEquals(0, halt.get());
			assertEquals(agent.getLeaseDeadlineBootNanos(), guard.getMinLeaseDeadlineBootNanos());
			assertFalse(guard.isAnyTainted());
			agent.leaseDeadlineBootNanos = 1;
			guard.recompute(agents);
			assertThrows(Application.LeaseHaltedError.class, () -> guard.assertAllLeasesValidOrHalt(app, agents));
			assertEquals(44002, halt.get());
			assertTrue(guard.isAnyTainted());
		}
	}
}
