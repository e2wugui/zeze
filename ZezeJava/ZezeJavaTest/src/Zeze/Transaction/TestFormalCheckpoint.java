package Zeze.Transaction;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import harness.Fast;
import harness.FastServerIds;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

/** S4/S5 implementation witnesses; backend is real RocksDB, no SM/GlobalCoordinator. */
@Timeout(360)
public class TestFormalCheckpoint {
	private static final long CHILD_START_NANOS = System.nanoTime();

	@TempDir Path temp;

	static final class Value extends Bean {
		long value;
		@Nullable Runnable afterEncode;
		boolean poison;
		Value(long value) { this.value = value; }
		@Override public void encode(ByteBuffer bb) {
			bb.WriteLong(value); // freeze old value before the controlled interleaving
			if (poison) throw new IllegalStateException("formal encoding failure");
			var hook = afterEncode;
			afterEncode = null;
			if (hook != null) hook.run();
		}
		@Override public void decode(IByteBuffer bb) { value = bb.ReadLong(); }
		@Override public Value copy() { return new Value(value); }
	}
	static final class Values extends TableX<Long, Value> {
		Values() { super(991970, "TestFormalCheckpoint_Values"); }
		Values(int id, String name) { super(id, name); }
		@Override public boolean isMemory() { return false; }
		@Override public Class<Long> getKeyClass() { return Long.class; }
		@Override public Class<Value> getValueClass() { return Value.class; }
		@Override public Value newValue() { return new Value(0); }
		@Override public Long decodeKey(ByteBuffer bb) { return bb.ReadLong(); }
		@Override public ByteBuffer encodeKey(Long key) {
			var bb = ByteBuffer.Allocate(); bb.WriteLong(key); return bb;
		}
		@Override public Long decodeKeyResultSet(java.sql.ResultSet rs) throws java.sql.SQLException { return rs.getLong("__key"); }
		@Override public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement st, Long key) { st.appendLong("__key", key); }
	}
	static Application start(Path path, Values table, String mode, int offset) throws Exception {
		return start(path, table, mode, offset, false);
	}
	private static Application start(Path path, Values table, String mode, int offset, boolean traceChild)
			throws Exception {
		return start(path, table, mode, offset, traceChild, null);
	}
	private static Application start(Path path, Values table, String mode, int offset, boolean traceChild,
									 @Nullable Values second) throws Exception {
		var c = new Config();
		c.setServerId(FastServerIds.TEST_FORMAL_CHECKPOINT + offset);
		c.setServiceManager("disable");
		c.setCheckpointMode(mode.equals("immediate") ? CheckpointMode.Immediately : CheckpointMode.Table);
		c.setCheckpointPeriod(3_600_000);
		var tc = new Config.TableConf();
		tc.setCheckpointWhenCommit(mode.equals("whenCommit"));
		c.setDefaultTableConf(tc);
		var db = new Config.DatabaseConf();
		db.setDatabaseType(Config.DbType.RocksDb);
		db.setDatabaseUrl(path.toAbsolutePath().toString());
		// Hard halt leaves InUse; this standalone deployment has no coordination.
		db.setDisableOperates(true);
		c.getDatabaseConfMap().put("", db);
		if (traceChild) {
			stage("rocks-init-begin");
			Class.forName(Zeze.Util.RocksDatabase.class.getName());
			stage("rocks-init-end");
		}
		var app = new Application("TestFormalCheckpoint" + offset, c);
		if (traceChild)
			stage("application-constructed");
		app.addTable("", table);
		if (second != null)
			app.addTable("", second);
		if (traceChild)
			stage("application-start-begin");
		app.start();
		if (traceChild)
			stage("application-start-end");
		return app;
	}
	static Record1<Long, Value> put(Application app, Values table, long key, long value) {
		assertEquals(0, app.newProcedure(() -> { table.put(key, new Value(value)); return 0; }, "formal.put").call());
		return Objects.requireNonNull(Objects.requireNonNull(table.getCache()).get(key));
	}
	static void flush(Application app, Record r) {
		RelativeRecordSet.flush(Objects.requireNonNull(app.getCheckpoint()), r.getRelativeRecordSet());
	}
	static long disk(Values t, long key) {
		var v = t.selectFromDatabase(key); return v != null ? v.value : -1;
	}
	static void await(CountDownLatch latch) {
		try { assertTrue(latch.await(20, TimeUnit.SECONDS)); }
		catch (InterruptedException e) { throw new AssertionError(e); }
	}

	@Fast
	@Test void oldFlushFinishesBeforeTheNextSameGroupCommit() throws Exception {
		var table = new Values();
		var app = start(temp.resolve("ordered"), table, "async", 0);
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var pool = Executors.newFixedThreadPool(2);
		try {
			var r = put(app, table, 1, 1);
			((Value)Objects.requireNonNull(r.getDirtyValue())).afterEncode = () -> { entered.countDown(); await(release); };
			var f = pool.submit(() -> flush(app, r));
			await(entered);
			var writerThread = new AtomicReference<Thread>();
			var w = pool.submit(() -> {
				writerThread.set(Thread.currentThread());
				return put(app, table, 1, 2);
			});
			long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
			var group = r.getRelativeRecordSet();
			while (writerThread.get() == null || !group.hasQueuedThread(writerThread.get())) {
				assertFalse(w.isDone(), "writer finished before the snapshot was released");
				assertTrue(System.nanoTime() < until, "writer did not queue on the held record group");
				java.util.concurrent.locks.LockSupport.parkNanos(100_000);
			}
			assertFalse(w.isDone());
			release.countDown();
			f.get(20, TimeUnit.SECONDS); w.get(20, TimeUnit.SECONDS);
			assertEquals(1, disk(table, 1));
			assertTrue(r.getDirty(), "the later commit remains dirty");
			flush(app, r);
			assertEquals(2, disk(table, 1));
			assertFalse(r.getDirty());
		} finally { release.countDown(); pool.close(); app.stop(); }
	}

	@Fast
	@Test void failedEncodingRetainsTheWholeGroupAndRetriesLatestValues() throws Exception {
		var table = new Values(); var app = start(temp.resolve("retry"), table, "async", 1);
		try {
			assertEquals(0, app.newProcedure(() -> {
				table.put(1L, new Value(11)); table.put(2L, new Value(12)); return 0;
			}, "formal.group").call());
			var r = Objects.requireNonNull(Objects.requireNonNull(table.getCache()).get(1L));
			var r2 = Objects.requireNonNull(table.getCache().get(2L));
			assertSame(r.getRelativeRecordSet(), r2.getRelativeRecordSet());
			var value = (Value)Objects.requireNonNull(r2.getDirtyValue()); value.poison = true;
			app.checkpointRun(); // Deliberately catches failed units and returns normally.
			assertEquals(-1, disk(table, 1)); assertEquals(-1, disk(table, 2));
			assertTrue(r.getDirty()); assertTrue(r2.getDirty());
			assertTrue(Objects.requireNonNull(app.getCheckpoint()).relativeRecordSetMap.contains(r.getRelativeRecordSet()));
			value.poison = false;
			put(app, table, 1, 21);
			app.checkpointRun();
			assertEquals(21, disk(table, 1)); assertEquals(12, disk(table, 2));
			assertFalse(r.getDirty()); assertFalse(r2.getDirty());
		} finally { app.stop(); }
	}

	@Fast
	@Test void rollbackNeverEntersTheCheckpointSnapshot() throws Exception {
		var table = new Values(); var app = start(temp.resolve("rollback"), table, "async", 2);
		try {
			var r = put(app, table, 1, 31);
			assertEquals(7, app.newProcedure(() -> { table.put(1L, new Value(99)); return 7; }, "formal.rollback").call());
			flush(app, r); assertEquals(31, disk(table, 1));
		} finally { app.stop(); }
	}
	@Fast
	@Test void independentWritesCanPersistOutsideGlobalCommitOrderButDependenciesMerge() throws Exception {
		var table = new Values(); var app = start(temp.resolve("groups"), table, "async", 5);
		try {
			put(app, table, 1, 1); var second = put(app, table, 2, 2);
			flush(app, second);
			assertEquals(-1, disk(table, 1)); assertEquals(2, disk(table, 2));
			var third = put(app, table, 3, 3);
			assertEquals(0, app.newProcedure(() -> {
				assertNotNull(table.get(3L)); table.put(4L, new Value(4)); return 0;
			}, "formal.dependency").call());
			var fourth = Objects.requireNonNull(Objects.requireNonNull(table.getCache()).get(4L));
			assertSame(third.getRelativeRecordSet(), fourth.getRelativeRecordSet());
			flush(app, fourth);
			assertEquals(3, disk(table, 3)); assertEquals(4, disk(table, 4));
		} finally { app.stop(); }
	}

	@Fast
	@Test void reversedBatchesBorrowPoolsInTheSameOrder() throws Exception {
		var a = new Values();
		var b = new Values(991971, "TestFormalCheckpoint_Second");
		var app = start(temp.resolve("pools"), a, "async", 0, false, b);
		try (var workers = Executors.newFixedThreadPool(2)) {
			var first = inject(a);
			var second = inject(b);
			first.getConf().setName("A");
			second.getConf().setName("B");
			var forward = List.<Record>of(put(app, a, 1, 10), put(app, b, 1, 11));
			var reverse = List.<Record>of(put(app, b, 2, 22), put(app, a, 2, 20));
			var checkpoint = Objects.requireNonNull(app.getCheckpoint());
			var ready = new CountDownLatch(2);
			var tasks = Stream.of(forward, reverse).map(batch -> workers.submit(() -> {
				ready.countDown();
				await(ready);
				var order = new java.util.ArrayList<String>();
				FaultDatabase.order.set(order);
				try {
					checkpoint.flush(batch);
					return order;
				} finally {
					FaultDatabase.order.remove();
				}
			})).toList();
			for (var task : tasks)
				assertEquals(List.of("A", "B"), task.get(20, TimeUnit.SECONDS));
			assertEquals(1, first.pool.availablePermits());
			assertEquals(1, second.pool.availablePermits());
			assertEquals(11, disk(b, 1));
			assertEquals(20, disk(a, 2));
		} finally {
			app.stop();
		}
	}

	/** Wrap only the primary storage boundary, preserving the actual RocksDB transaction. */
	static final class FaultDatabase extends Database {
		static final ThreadLocal<@Nullable List<String>> order = new ThreadLocal<>();
		final Semaphore pool = new Semaphore(1);
		final Database delegate;
		final Database.Table target;
		int failuresLeft;
		final java.util.ArrayList<Tx> attempts = new java.util.ArrayList<>();
		String crashAt = "";
		FaultDatabase(Values table) {
			super(null, new Config.DatabaseConf());
			target = Objects.requireNonNull(table.getStorage()).getDatabaseTable();
			delegate = target.getDatabase();
		}
		final class Tx implements Database.Transaction {
			final Database.Transaction inner = delegate.beginTransaction();
			boolean rolledBack;
			boolean closed;
			@Override public void commit() {
				attempts.add(this);
				if (crashAt.equals("beforeDb")) halt(crashAt);
				if (failuresLeft-- > 0) throw new IllegalStateException("formal transient conflict");
				inner.commit();
				if (crashAt.equals("afterDb")) halt(crashAt);
			}
			@Override public void rollback() { inner.rollback(); rolledBack = true; }
			@Override public void close() throws Exception {
				inner.close();
				closed = true;
				if (order.get() != null)
					pool.release();
			}
		}
		@Override public Database.Transaction beginTransaction() {
			var trace = order.get();
			if (trace == null)
				return new Tx();
			try {
				assertTrue(pool.tryAcquire(5, TimeUnit.SECONDS));
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
			trace.add(getConf().getName());
			return new Tx();
		}
		@Override public boolean isLocalSingleProcess() { return delegate.isLocalSingleProcess(); }
		@Override public boolean supportsLeaseFence() { return delegate.supportsLeaseFence(); }
		@Override public void activateFenceSlot(String deploymentId, long permissionEpoch, int slotId) {
			delegate.activateFenceSlot(deploymentId, permissionEpoch, slotId);
		}
		@Override public void checkAndAdvanceFence(Database.Transaction tx, String deploymentId,
												   long permissionEpoch, int slotId, long nextSeq) {
			delegate.checkAndAdvanceFence(((Tx)tx).inner, deploymentId, permissionEpoch, slotId, nextSeq);
		}
		@Override public boolean isTransientWriteConflict(Throwable e) {
			return e instanceof IllegalStateException && e.getMessage().equals("formal transient conflict");
		}
		@Override public Database.Table openTable(String name, int id) {
			return (Database.Table)Proxy.newProxyInstance(Database.Table.class.getClassLoader(),
					new Class<?>[]{Database.Table.class}, (proxy, method, args) -> {
						if (method.getName().equals("getDatabase")) return this;
						if (args != null && args.length > 0 && args[0] instanceof FaultDatabase.Tx tx)
							args[0] = tx.inner;
						try { return method.invoke(target, args); }
						catch (InvocationTargetException e) { throw e.getCause(); }
					});
		}
	}
	static FaultDatabase inject(Values table) throws Exception {
		var db = new FaultDatabase(table); table.setDatabase(db);
		var field = TableX.class.getDeclaredField("storage"); field.setAccessible(true);
		field.set(table, new Storage<>(table, db, table.getName())); return db;
	}
	@Fast
	@Test void transientDatabaseFailureReplaysTheSnapshotInANewTransaction() throws Exception {
		var table = new Values(); var app = start(temp.resolve("db-retry"), table, "async", 3);
		try {
			var r = put(app, table, 1, 41); var db = inject(table); db.failuresLeft = 1;
			flush(app, r);
			assertEquals(2, db.attempts.size());
			var first = db.attempts.get(0);
			var second = db.attempts.get(1);
			assertNotSame(first.inner, second.inner);
			assertTrue(first.rolledBack && first.closed);
			assertTrue(second.closed);
			assertFalse(second.rolledBack);
			assertEquals(41, disk(table, 1)); assertFalse(r.getDirty());
		} finally { app.stop(); }
	}

	private static long elapsedMs(long begin) {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
	}
	private static void stage(String name) {
		System.out.println("FORMAL_CHILD stage=" + name + " epochMs=" + System.currentTimeMillis()
				+ " elapsedMs=" + elapsedMs(CHILD_START_NANOS));
	}
	static void halt(String point) {
		stage("halt-" + point);
		System.out.println("CRASH " + point); System.out.flush(); Runtime.getRuntime().halt(73);
	}
	public static void main(String[] args) throws Exception {
		Zeze.Metadata.Schema.builder().build();
		stage("main-enter");
		String mode = args[0], point = args[1];
		var table = new Values(); var app = start(Path.of("primary"), table, mode, 4, true);
		if (point.equals("verify")) {
			stage("disk-verify-begin");
			assertEquals(Long.parseLong(args[2]), disk(table, 1));
			assertEquals(Long.parseLong(args[2]), disk(table, 2));
			stage("reload-begin");
			assertEquals(0, app.newProcedure(() -> {
				var a = table.get(1L); var b = table.get(2L);
				assertEquals(Long.parseLong(args[2]), a != null ? a.value : -1);
				assertEquals(Long.parseLong(args[2]), b != null ? b.value : -1); return 0;
			}, "formal.reload").call());
			stage("application-stop-begin");
			app.stop();
			stage("application-stop-end");
			System.out.println("VERIFIED"); return;
		}
		if (point.equals("beforeDb") || point.equals("afterDb")) inject(table).crashAt = point;
		stage("procedure-begin");
		assertEquals(0, app.newProcedure(() -> {
			var a = new Value(51); var b = new Value(51);
			if (point.equals("encoded")) a.afterEncode = () -> halt(point);
			table.put(1L, a); table.put(2L, b); return 0;
		}, "formal.child.commit").call());
		stage("procedure-end");
		if (point.equals("response")) halt(point);
		var r = Objects.requireNonNull(Objects.requireNonNull(table.getCache()).get(1L));
		stage("checkpoint-flush-begin");
		flush(app, r);
		stage("checkpoint-flush-end");
		assertFalse(r.getDirty()); halt(point); // after clean, without stop/shutdown hooks
	}
	private void child(Path dir, String mode, String point, long expected, int exit) throws Exception {
		long prepareBegin = System.nanoTime();
		var arguments = List.of("-ea", "-Dzeze.test.env=off", "-cp", harness.ForkedJvmExtension.classpath(getClass()), getClass().getName(), mode, point, Long.toString(expected));
		var argFile = dir.resolve("java.args");
		Files.write(argFile, arguments.stream().map(s -> '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"').toList(),
				Charset.forName(System.getProperty("native.encoding", "UTF-8")));
		var log = dir.resolve(point + ".log");
		var label = " scenario=" + dir.getFileName() + " child=" + point;
		long launch = System.nanoTime();
		System.out.println("FORMAL_PARENT stage=launch" + label + " epochMs=" + System.currentTimeMillis()
				+ " prepareMs=" + TimeUnit.NANOSECONDS.toMillis(launch - prepareBegin));
		boolean windows = System.getProperty("os.name").startsWith("Windows");
		var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString(), "@" + argFile)
				.directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		long started = System.nanoTime();
		System.out.println("FORMAL_PARENT stage=started" + label + " pid=" + process.pid()
				+ " epochMs=" + System.currentTimeMillis() + " launchMs="
				+ TimeUnit.NANOSECONDS.toMillis(started - launch));
		try {
			assertTrue(process.waitFor(60, TimeUnit.SECONDS), "child timeout: " + log);
			assertEquals(exit, process.exitValue(), () -> { try { return Files.readString(log); } catch (Exception e) { return e.toString(); } });
			assertTrue(Files.readString(log).contains(exit == 73 ? "CRASH " + point : "VERIFIED"));
		} finally {
			boolean alive = process.isAlive();
			System.out.println("FORMAL_PARENT stage=wait-end" + label + " epochMs=" + System.currentTimeMillis()
					+ " waitMs=" + elapsedMs(started) + " exit=" + (alive ? "running" : process.exitValue()));
			try {
				// Copy timing markers before JUnit cleans up the temporary directory, including on timeout.
				try (var lines = Files.lines(log)) {
					lines.filter(line -> line.startsWith("FORMAL_CHILD "))
							.forEach(line -> System.out.println(line + label));
				} catch (java.io.IOException | java.io.UncheckedIOException e) {
					System.out.println("FORMAL_PARENT stage=trace-read-failed" + label + " " + e);
				}
			} finally {
				if (alive) { process.destroyForcibly(); assertTrue(process.waitFor(10, TimeUnit.SECONDS), "child survived: " + log); }
			}
		}
	}

	// 启动 30 个子进程，归入 integrationTest。
	static Stream<Arguments> crashScenarios() {
		return Stream.of("async", "immediate", "whenCommit").flatMap(mode ->
				Stream.of("encoded", "beforeDb", "afterDb", "clean", "response")
						.map(point -> Arguments.of(mode, point)));
	}

	@ParameterizedTest(name = "{0} / {1}")
	@MethodSource("crashScenarios")
	void hardCrashAndRestartRetainOnlyTheCommittedBackend(String mode, String point) throws Exception {
		var dir = Files.createDirectory(temp.resolve(mode + "-" + point));
		long expected = point.equals("encoded") || point.equals("beforeDb")
				|| mode.equals("async") && point.equals("response") ? -1 : 51;
		child(dir, mode, point, expected, 73);
		child(dir, mode, "verify", expected, 0);
		System.out.println("CRASH_RESTART_VERIFIED mode=" + mode + " point=" + point + " value=" + expected);
	}
}
