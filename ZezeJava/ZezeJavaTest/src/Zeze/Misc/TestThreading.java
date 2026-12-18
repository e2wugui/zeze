package Zeze.Misc;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import Zeze.Component.Threading;
import demo.App;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class TestThreading {
	private Threading threading;

	@BeforeEach
	public void before() throws Exception {
		App.Instance.Start();
		threading = requireNonNull(requireNonNull(requireNonNull(App.Instance.Zeze).getServiceManager()).getThreading());
	}

	// Threading 的远端所有者包含线程 ID。竞争者必须自行释放意外取得的锁。
	private static boolean compete(BooleanSupplier acquire, Runnable release) throws Exception {
		var task = new FutureTask<>(() -> {
			if (!acquire.getAsBoolean())
				return false;
			release.run();
			return true;
		});
		Thread.startVirtualThread(task);
		try {
			return task.get(15, TimeUnit.SECONDS);
		} finally {
			task.cancel(true);
		}
	}

	@Test
	public void timedAcquisitionsFailWhileResourcesAreHeld() throws Exception {
		var id = UUID.randomUUID();
		var mutex = threading.openMutex("timeout_mutex_" + id);
		var semaphore = threading.createSemaphore("timeout_semaphore_" + id, 10);
		var rw = threading.openReadWriteLock("timeout_rwlock_" + id);
		assertTrue(mutex.tryLock());
		try {
			assertFalse(compete(() -> mutex.tryLock(100), mutex::unlock));
		} finally {
			mutex.unlock();
		}
		assertTrue(semaphore.tryAcquire(10, 0));
		try {
			assertFalse(compete(() -> semaphore.tryAcquire(100), semaphore::release));
		} finally {
			semaphore.release(10);
		}
		assertTrue(rw.tryEnterRead());
		try {
			assertFalse(compete(() -> rw.tryEnterWrite(100), rw::exitWrite));
		} finally {
			rw.exitRead();
		}
	}

	@Test
	public void testMutex() throws Exception {
		var mutex = threading.openMutex("mutex_" + UUID.randomUUID());
		assertTrue(mutex.tryLock(1000));
		try {
			assertFalse(compete(mutex::tryLock, mutex::unlock));
		} finally {
			mutex.unlock();
		}
		assertTrue(compete(mutex::tryLock, mutex::unlock));
	}

	@Test
	public void testSemaphore() throws Exception {
		var semaphore = threading.createSemaphore("semaphore_" + UUID.randomUUID(), 10);
		assertTrue(semaphore.tryAcquire(5, 1000));
		try {
			assertTrue(compete(() -> semaphore.tryAcquire(5, 1000), () -> {
				try {
					boolean extra = semaphore.tryAcquire();
					if (extra)
						semaphore.release();
					assertFalse(extra, "5 + 5 must exhaust the semaphore");
				} finally {
					semaphore.release(5);
				}
			}));
		} finally {
			semaphore.release(5);
		}
		assertTrue(compete(() -> semaphore.tryAcquire(10, 0), () -> semaphore.release(10)));
	}

	@Test
	public void testRWLock() throws Exception {
		var rw = threading.openReadWriteLock("rw_" + UUID.randomUUID());
		assertTrue(rw.tryEnterRead(1000));
		try {
			assertTrue(rw.tryEnterRead(1000));
			try {
				assertFalse(compete(rw::tryEnterWrite, rw::exitWrite));
			} finally {
				rw.exitRead();
			}
			assertFalse(compete(rw::tryEnterWrite, rw::exitWrite));
		} finally {
			rw.exitRead();
		}
		assertTrue(compete(rw::tryEnterWrite, rw::exitWrite));
	}
}
