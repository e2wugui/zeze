package Zeze.Transaction;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Config;
import Zeze.Net.TcpSocket;
import Zeze.Services.GlobalCacheManagerAsyncServer;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;
import harness.FastServerIds;
import harness.ForkedJvmExtension;
import harness.proc.Procs;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.jspecify.annotations.Nullable;
import static org.junit.jupiter.api.Assertions.*;

/** Real GCM, shared backend, terminal commit barrier and actual child-JVM halt. */
@Fast
@Order(2)
@Timeout(120)
public class TestGlobalFatalSaveWindow {
	private static final long SAVE_WINDOW_MS = 10_000;
	private static final long BLOCKED_WINDOW_MS = 3_000;

	@TempDir Path temp;
	static final AtomicInteger nextId = new AtomicInteger(FastServerIds.TEST_GLOBAL_FATAL_HALT + 1);
	static final class Node implements AutoCloseable {
		final Application app;
		final TestFormalCheckpoint.Values table = new TestFormalCheckpoint.Values();
		Node(int id, int port, String url) throws Exception {
			var c = new Config();
			c.setServerId(id);
			c.setServiceManager("disable");
			c.setDefaultTableConf(new Config.TableConf());
			c.setCheckpointPeriod(3_600_000);
			c.setCheckpointFlushMode(CheckpointFlushMode.SingleThread);
			c.setGlobalCacheManagerHostNameOrAddress("127.0.0.1");
			c.setGlobalCacheManagerPort(port);
			var db = new Config.DatabaseConf();
			db.setDatabaseUrl(url);
			c.getDatabaseConfMap().put("", db);
			app = new Application("FatalSaveWindow" + id, c);
			app.addTable("", table);
			app.start();
		}
		void put(long n) { TestFormalCheckpoint.put(app, table, 1, n); }
		GlobalAgentBase agent() { return Objects.requireNonNull(app.getGlobalAgent()).getAgent(0); }
		@Override public void close() throws Exception { app.stop(); }
	}

	static int port(GlobalCacheManagerAsyncServer gcm) throws Exception {
		var f = GlobalCacheManagerAsyncServer.class.getDeclaredField("serverSocket");
		f.setAccessible(true);
		return Objects.requireNonNull(((TcpSocket)f.get(gcm)).getLocalInet()).getPort();
	}

	// Only wrap commit to record externally observable evidence AFTER the shared DB accepted the write.
	static void recordCommits(TestFormalCheckpoint.Values table) throws Exception {
		var target = Objects.requireNonNull(table.getStorage()).getDatabaseTable();
		var delegate = target.getDatabase();
		class WitnessDb extends Database {
			WitnessDb() { super(null, new Config.DatabaseConf()); }
			@Override public boolean supportsLeaseFence() { return delegate.supportsLeaseFence(); }
			@Override public void activateFenceSlot(String deploymentId, long permissionEpoch, int slotId) {
				delegate.activateFenceSlot(deploymentId, permissionEpoch, slotId);
			}
			@Override public void checkAndAdvanceFence(Database.Transaction tx, String deploymentId,
													   long permissionEpoch, int slotId, long nextSeq) {
				delegate.checkAndAdvanceFence(((Tx)tx).inner, deploymentId, permissionEpoch, slotId, nextSeq);
			}
			final class Tx implements Database.Transaction {
				final Database.Transaction inner = delegate.beginTransaction();
				@Override public void commit() {
					inner.commit();
					long committedAt = System.currentTimeMillis();
					System.out.println("commitCompleted=" + committedAt);
					try {
						Files.writeString(Path.of("committedAt"), Long.toString(committedAt));
						Files.writeString(Path.of("saved"), Long.toString(TestFormalCheckpoint.disk(table, 1)));
					}
					catch (Exception e) { throw new AssertionError(e); }
				}
				@Override public void rollback() { inner.rollback(); }
				@Override public void close() throws Exception { inner.close(); }
			}
			@Override public Database.Transaction beginTransaction() { return new Tx(); }
			@Override public Database.Table openTable(String name, int id) {
				return (Database.Table)Proxy.newProxyInstance(Database.Table.class.getClassLoader(),
						new Class<?>[]{Database.Table.class}, (proxy, method, args) -> {
							if (method.getName().equals("getDatabase")) return this;
							if (args != null && args.length > 0 && args[0] instanceof Tx tx) args[0] = tx.inner;
							try { return method.invoke(target, args); }
							catch (InvocationTargetException e) { throw e.getCause(); }
						});
			}
		}
		var db = new WitnessDb();
		table.setDatabase(db);
		var f = TableX.class.getDeclaredField("storage"); f.setAccessible(true);
		f.set(table, new Storage<>(table, db, table.getName()));
	}

	public static void main(String[] args) throws Exception {
		Task.tryInitThreadPool();
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.start(InetAddress.getLoopbackAddress(), 0, new Config());
		var n = new Node(FastServerIds.TEST_GLOBAL_FATAL_HALT, port(gcm), "fatal_child_shared");
		n.put(17);
		recordCommits(n.table);
		Objects.requireNonNull(n.app.getAchillesHeelDaemon()).stopAndJoin();
		var r = Objects.requireNonNull(Objects.requireNonNull(n.table.getCache()).get(1L));
		var v = (TestFormalCheckpoint.Value)Objects.requireNonNull(r.getDirtyValue());
		boolean blocked = args[0].equals("blocked");
		boolean release = args[0].equals("release");
		if (blocked)
			v.afterEncode = () -> {
				markEncoding();
				TestFormalCheckpoint.await(new CountDownLatch(1));
			};
		else {
			var attempts = new AtomicInteger();
			v.afterEncode = () -> {
				// An already-running transaction and a new attempt cannot publish behind the final snapshot.
				assertEquals(Procedure.Closed, n.app.newProcedure(() -> {
					n.table.put(1L, new TestFormalCheckpoint.Value(99)); return 0;
				}, "fatal.rejected").call());
				// release 用例覆盖一次超过旧窗口（实际仅 3 秒）的慢保存。
				try {
					markEncoding();
					if (release)
						Thread.sleep(3300);
					else {
						long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SAVE_WINDOW_MS);
						while (!Files.exists(Path.of("resume"))) {
							assertTrue(System.nanoTime() - deadline < 0, "parent did not release encoder");
							Thread.sleep(10);
						}
					}
				} catch (InterruptedException e) {
					throw new AssertionError(e);
				}
				assertEquals(1, attempts.incrementAndGet());
				try {
					Files.createFile(Path.of("hookCompleted"));
				} catch (IOException e) {
					throw new AssertionError(e);
				}
			};
		}
		var agent = n.agent();
		var cfg = agent.getConfig();
		// 用真实截止时间反推 activeTime，避免安全余量变化再次压缩测试预算。
		long window = blocked ? BLOCKED_WINDOW_MS : SAVE_WINDOW_MS;
		long offset = agent.getFatalSaveDeadline() - agent.getActiveTime();
		agent.setActiveTime(System.currentTimeMillis() + window - offset);
		if (release) {
			// release 用例验证 GlobalAgentBase 旧/Raft Releaser 路径的固定保存窗口契约。
			var ga = (GlobalAgent)Objects.requireNonNull(n.app.getGlobalAgent());
			var leaseEnabledField = GlobalAgent.Agent.class.getDeclaredField("leaseEnabled");
			leaseEnabledField.setAccessible(true);
			leaseEnabledField.setBoolean(agent, false);
			var anyLeaseField = GlobalAgent.class.getDeclaredField("anyLeaseEnabled");
			anyLeaseField.setAccessible(true);
			anyLeaseField.setBoolean(ga, false);
			// Keep the real Releaser waiting on Lockey while the final checkpoint saves the committed value.
			var key = n.app.getLocks().get(new TableKey(n.table.getId(), 1L));
			key.enterWriteLock();
			agent.startRelease(n.app, null);
			assertEquals(GlobalAgentBase.CheckReleaseResult.Timeout,
					agent.checkReleaseTimeout(System.currentTimeMillis(), cfg.serverReleaseTimeout));
			long deadline = agent.getFatalSaveDeadline();
			agent.setActiveTime(System.currentTimeMillis());
			assertEquals(deadline, agent.getFatalSaveDeadline(), "late heartbeat must not renew stuck release");
		} else {
			// 范式 D：同步对齐单调租约截止时间到本次测试窗口。
			var ga = (GlobalAgent)Objects.requireNonNull(n.app.getGlobalAgent());
			long bootDeadline = Zeze.Util.BootClock.bootTimeNanos() + TimeUnit.MILLISECONDS.toNanos(window);
			var deadlineField = GlobalAgent.Agent.class.getDeclaredField("leaseDeadlineBootNanos");
			deadlineField.setAccessible(true);
			deadlineField.setLong(agent, bootDeadline);
			var minDeadlineField = GlobalAgent.class.getDeclaredField("minLeaseDeadlineBootNanos");
			minDeadlineField.setAccessible(true);
			minDeadlineField.setLong(ga, bootDeadline);
		}
		Files.writeString(Path.of("ready"), Long.toString(agent.getFatalSaveDeadline()));
		System.out.println("saveStarted=" + System.currentTimeMillis());
		Application.haltAfterCheckpoint(n.app, 73);
	}

	private static void markEncoding() {
		try {
			Files.writeString(Path.of("encoding"), Long.toString(System.currentTimeMillis()));
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	private static void archiveChild(Path dir, Path archive, long observedExit, String exitCode) throws IOException {
		Files.createDirectories(archive);
		for (var file : List.of("child.log", "ready", "encoding", "hookCompleted", "committedAt", "saved")) {
			var source = dir.resolve(file);
			if (Files.exists(source))
				Files.copy(source, archive.resolve(file), StandardCopyOption.REPLACE_EXISTING);
			else
				Files.deleteIfExists(archive.resolve(file));
		}
		var ready = dir.resolve("ready");
		var saved = dir.resolve("saved");
		Files.writeString(archive.resolve("timing.txt"),
				"deadline=" + (Files.exists(ready) ? Files.readString(ready) : "missing")
				+ "\nreadyAt=" + (Files.exists(ready) ? Files.getLastModifiedTime(ready).toMillis() : "missing")
				+ "\nsavedAt=" + (Files.exists(saved) ? Files.getLastModifiedTime(saved).toMillis() : "missing")
				+ "\nobservedExit=" + observedExit + "\nexitCode=" + exitCode + "\n");
	}

	void child(String mode, boolean saved) throws Exception {
		var dir = Files.createDirectory(temp.resolve(mode));
		var args = dir.resolve("java.args");
		Files.write(args, Procs.shortLivedJavaArgs("-ea", "-Dzeze.test.env=off", "-cp",
				ForkedJvmExtension.frameworkClasspath(getClass()), getClass().getName(), mode)
				.stream().map(s -> '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"').toList(),
				Charset.forName(System.getProperty("native.encoding", "UTF-8")));
		var log = dir.resolve("child.log");
		var p = new ProcessBuilder(Procs.JAVAW, "@" + args)
				.directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		var archive = Path.of("../formal/integration/build/fatal-redo/children", mode);
		long observedExit = 0;
		@Nullable Throwable failure = null;
		try {
			var encoding = dir.resolve("encoding");
			long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(50);
			if (mode.equals("fatal")) {
				while (p.isAlive() && !Files.exists(encoding) && System.nanoTime() - until < 0)
					Thread.sleep(10);
				if (Files.exists(encoding))
					Files.createFile(dir.resolve("resume"));
			}
			assertTrue(p.waitFor(until - System.nanoTime(), TimeUnit.NANOSECONDS),
					"child JVM did not exit within 50 seconds");
			observedExit = System.currentTimeMillis();
			ForkedJvmExtension.checkLinkage(Files.readString(log));
			assertEquals(73, p.exitValue(), () -> {
				try { return Files.readString(log); } catch (Exception e) { return e.toString(); }
			});
			assertTrue(Files.exists(dir.resolve("ready")));
			long deadline = Long.parseLong(Files.readString(dir.resolve("ready")));
			assertTrue(Files.exists(encoding), "未进入脏值编码");
			assertTrue(Long.parseLong(Files.readString(encoding)) <= deadline, "权限到期前未开始编码");
			if (!saved)
				assertTrue(observedExit >= deadline, "阻塞保存不应提前放弃");
			// 观察容差覆盖父进程在子进程退出后的调度延迟。
			assertTrue(observedExit <= deadline + 20_000, "child exceeded protected deadline plus observation tolerance");
			assertEquals(saved, Files.exists(dir.resolve("saved")));
			if (saved) {
				assertTrue(Files.exists(dir.resolve("hookCompleted")), "保存探针失败后重试不得冒充成功");
				assertTrue(Long.parseLong(Files.readString(dir.resolve("committedAt"))) <= deadline,
						"提交时已超过保护期限");
				assertEquals("17", Files.readString(dir.resolve("saved")));
			} else
				assertFalse(Files.exists(dir.resolve("committedAt")));
		} catch (Throwable e) {
			failure = e;
			throw e;
		} finally {
			try {
				if (p.isAlive()) {
					p.destroyForcibly();
					if (p.waitFor(10, TimeUnit.SECONDS))
						observedExit = System.currentTimeMillis();
				}
				// 失败现场单独保留，后续 soak 成功不能覆盖。归档异常也不能掩盖首个断言。
				if (failure != null)
					archive = archive.resolve("failed-" + temp.getFileName());
				archiveChild(dir, archive, observedExit, p.isAlive() ? "still running" : Integer.toString(p.exitValue()));
			} catch (Exception e) {
				if (failure == null)
					throw e;
				failure.addSuppressed(e);
			}
		}
	}

	@Test void failedChildEvidenceSurvivesMissingSaveMarker() throws Exception {
		var dir = Files.createDirectory(temp.resolve("incomplete"));
		var archive = Files.createDirectory(temp.resolve("archive"));
		Files.writeString(archive.resolve("saved"), "old");
		Files.writeString(dir.resolve("child.log"), "before save");
		Files.writeString(dir.resolve("ready"), "1234");
		archiveChild(dir, archive, 1240, "73");
		assertEquals("before save", Files.readString(archive.resolve("child.log")));
		assertFalse(Files.exists(archive.resolve("saved")));
		var timing = Files.readString(archive.resolve("timing.txt"));
		assertTrue(timing.contains("deadline=1234"));
		assertTrue(timing.contains("savedAt=missing"));
		assertTrue(timing.contains("observedExit=1240"));
	}

	@Regression
	@Test void nonReleaseFatalActuallySavesBeforeHalt() throws Exception { child("fatal", true); }
	@Regression
	@Test void releaseTimeoutStillHasAProtectedSavingWindow() throws Exception { child("release", true); }
	@Regression
	@Test void permanentlyBlockedSavingStillExitsBeforeReclaim() throws Exception { child("blocked", false); }

	@Test void temporaryBackendFailureRetriesThenHandoffCannotReplayOldValue() throws Exception {
		Task.tryInitThreadPool();
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.start(InetAddress.getLoopbackAddress(), 0, new Config());
		int id = nextId.getAndAdd(2);
		try (var a = new Node(id, port(gcm), "fatal_handoff_" + id);
			 var b = new Node(id + 1, port(gcm), "fatal_handoff_" + id);
			 var pool = Executors.newFixedThreadPool(2)) {
			a.put(41);
			var db = TestFormalCheckpoint.inject(a.table);
			db.failuresLeft = 5; // Exhaust the first flush's four attempts; final-save loop must retry.
			var read = new CountDownLatch(1);
			var resume = new CountDownLatch(1);
			var late = pool.submit(() -> a.app.newProcedure(() -> {
				assertNotNull(a.table.get(1L)); read.countDown();
				assertTrue(resume.await(20, TimeUnit.SECONDS));
				a.table.put(1L, new TestFormalCheckpoint.Value(99)); return 0;
			}, "fatal.alreadyRunning").call());
			assertTrue(read.await(20, TimeUnit.SECONDS));
			var cp = Objects.requireNonNull(a.app.getCheckpoint());
			assertTrue(cp.tryBeginCommit()); // An admitted publisher still owns a commit permit.
			var saver = pool.submit(() -> { cp.saveBeforeFatalExit(); return null; });
			try {
				long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (cp.tryBeginCommit()) {
					cp.endCommit();
					assertTrue(System.nanoTime() - until < 0, "saving must close admission");
					Thread.sleep(5);
				}
				assertFalse(saver.isDone(), "final snapshot must wait for admitted publishers");
				assertEquals(-1, TestFormalCheckpoint.disk(a.table, 1));
			} finally { cp.endCommit(); resume.countDown(); }
			saver.get(30, TimeUnit.SECONDS);
			assertEquals(Procedure.Closed, late.get(20, TimeUnit.SECONDS));
			assertTrue(db.attempts.size() >= 6);
			assertEquals(41, TestFormalCheckpoint.disk(a.table, 1));
			b.put(52); // real Reduce and acquire from the now quiescent A
			b.app.checkpointRun();
			a.app.checkpointRun();
			assertEquals(52, TestFormalCheckpoint.disk(b.table, 1));
			assertEquals(Procedure.Closed, a.app.newProcedure(() -> {
				a.table.put(1L, new TestFormalCheckpoint.Value(53)); return 0;
			}, "fatal.newWriter").call());
			a.app.checkpointRun();
			assertEquals(52, TestFormalCheckpoint.disk(b.table, 1));
		} finally { gcm.stop(); }
	}
}
