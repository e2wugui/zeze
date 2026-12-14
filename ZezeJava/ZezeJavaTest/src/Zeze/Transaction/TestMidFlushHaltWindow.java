package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import harness.FastServerIds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import Zeze.Application;
import Zeze.Config;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 停机应等已经登记的业务和 Reduce 刷盘完成，再关闭本地缓存数据库。
 * 受控迭代器在登记后、打开数据库事务前阻塞，独立验证在途计数和停机等待。
 */
@Fast
public class TestMidFlushHaltWindow {
	// 独立serverId+url：@Fast类并行时避免本地RocksCache目录互撞（对齐TestStopCommitGate）。
	private static final int SERVER_ID = FastServerIds.TEST_MID_FLUSH_HALT_WINDOW;

	private Application app;

	@BeforeEach
	public void setUp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(SERVER_ID);
		conf.setDefaultTableConf(new Config.TableConf()); // 裸Config不会补默认值
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("r3x_mid_flush_halt_" + SERVER_ID);
		conf.getDatabaseConfMap().put("", dbConf);
		app = new Application("TestMidFlushHaltWindow", conf);
		app.start();
	}

	@AfterEach
	public void tearDown() throws Exception {
		if (app.getStartState() != Application.StartState.eStopped)
			app.stop(); // 已停实例幂等
	}

	private static boolean waitingForFlush(Thread thread) {
		if (thread.getState() == Thread.State.TIMED_WAITING) {
			for (var frame : thread.getStackTrace()) {
				if (frame.getClassName().equals(Checkpoint.class.getName())
						&& frame.getMethodName().equals("waitNoActiveFlush"))
					return true;
			}
		}
		return false;
	}

	@Test
	public void testStopWaitsInFlightFlushBeforeCloseDb() throws Exception {
		var checkpoint = requireNonNull(app.getCheckpoint());
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		Iterable<Record> records = () -> {
			entered.countDown();
			try {
				assertTrue(release.await(20, TimeUnit.SECONDS), "等待测试放行超时");
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AssertionError(e);
			}
			return List.<Record>of().iterator();
		};
		var flushError = new AtomicReference<@Nullable Throwable>();
		var stopError = new AtomicReference<@Nullable Throwable>();
		var flushThread = Thread.ofPlatform().daemon().unstarted(() -> {
			try {
				checkpoint.flush(records);
			} catch (Throwable e) {
				flushError.set(e);
			}
		});
		var stopThread = Thread.ofPlatform().daemon().unstarted(() -> {
			try {
				app.stop();
			} catch (Throwable e) {
				stopError.set(e);
			}
		});
		flushThread.start();
		try {
			assertTrue(entered.await(10, TimeUnit.SECONDS));
			stopThread.start();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (true) {
				assertTrue(System.nanoTime() < deadline, "停机未关闭刷盘入口");
				try {
					checkpoint.flush(List.of());
				} catch (IllegalStateException e) {
					assertEquals("checkpoint flush rejected after drain started", e.getMessage());
					break;
				}
				Thread.yield();
			}
			// waitNoActiveFlush 本身也会关闭入口，只能在确认生产代码已经关闭后探测。
			assertFalse(checkpoint.waitNoActiveFlush(0), "阻塞中的刷盘必须仍在计数");
			while (!waitingForFlush(stopThread)) {
				assertTrue(stopThread.isAlive() && System.nanoTime() < deadline, "停机必须等待在途刷盘");
				Thread.yield();
			}
			assertTrue(new File("zeze_local_" + SERVER_ID).isDirectory());
		} finally {
			release.countDown();
			flushThread.join(10_000);
			stopThread.join(10_000);
		}
		assertFalse(flushThread.isAlive());
		assertFalse(stopThread.isAlive());
		assertNull(flushError.get());
		assertNull(stopError.get());
		assertTrue(checkpoint.waitNoActiveFlush(0));
		assertEquals(Application.StartState.eStopped, app.getStartState());
	}

	/** 无在飞flush时stop照常完成（等待不引入额外阻塞）。 */
	@Test
	public void testStopUnblockedWithoutInFlightFlush() throws Exception {
		app.stop();
		assertEquals(Application.StartState.eStopped, app.getStartState());
	}
}
