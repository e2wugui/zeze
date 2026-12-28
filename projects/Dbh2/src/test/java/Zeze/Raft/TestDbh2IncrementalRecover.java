package Zeze.Raft;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import harness.Extra;
import harness.Fast;
import harness.RaftTestConfig;
import java.io.File;
import java.net.URLClassLoader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.BBatch;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BImportBatch;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.ImportBatch;
import Zeze.Builtin.Dbh2.InitBucket;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Config;
import Zeze.Dbh2.Dbh2StateMachine;
import Zeze.Dbh2.LogCommitBatch;
import Zeze.Dbh2.LogImportBatch;
import Zeze.Dbh2.LogInitBucket;
import Zeze.Dbh2.LogPrepareBatch;
import Zeze.Dbh2.LogUndoBatch;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** dbh2 在真实本地 RocksDB 上增量恢复与真进程崩溃原子性回归（无网络端口）。 */
@Fast
@Extra
public class TestDbh2IncrementalRecover {
	private static final int SERVER_ID = 8990;
	private static final String WATERMARK_TABLE = "Zeze.Dbh2.AppliedWatermark";
	private static final String CLIENT_ID = "test.dbh2.incrementalRecover";
	private static final Binary RPC_RESULT = binary("original-committed-result");
	private static final long MIGRATION_ID = 100L;

	@TempDir
	Path temporaryDirectory;
	private String dbHome;

	@BeforeEach
	public void setUp() {
		Task.tryInitThreadPool();
		dbHome = temporaryDirectory.resolve("dbh2").toAbsolutePath().toString();
	}

	@Test
	public void testRestartWithoutSnapshotKeepsAppliedPrefixAndReplaysOnlyTail() throws Exception {
		try (var node = new HeadlessNode(dbHome)) {
			node.apply(1, initImporting());
			node.apply(2, importPut("applied", "first"));
			node.save(3, importPut("tail", "last")); // 日志已提交到日志库，状态机批次尚未应用
			assertEquals(2, node.sequence().getLastApplied());
			assertNull(requireNonNull(node.machine.getBucket()).get(binary("tail")));
		}

		try (var node = new HeadlessNode(dbHome)) {
			assertEquals(2, node.sequence().getLastApplied(), "首次快照前的重启也应定位到应用水位");
			assertEquals(0, node.machine.snapshotLoads, "有效水位无需装载快照");
			assertEquals(binary("first"), requireNonNull(node.machine.getBucket()).get(binary("applied")));
			node.sequence().tryApply(node.sequence().readLog(3), 10);
			assertEquals(1, node.machine.importApplies, "只应用水位之后尚未完成的日志");
			assertEquals(binary("last"), node.machine.getBucket().get(binary("tail")));
		}
	}

	@Test
	public void testRestartWithSnapshotKeepsStateNewerThanSnapshot() throws Exception {
		try (var node = new HeadlessNode(dbHome)) {
			node.apply(1, initImporting());
			node.apply(2, importPut("base", "snapshot"));
			var snapshot = node.machine.snapshot(Path.of(dbHome, "snapshot.base.zip").toString());
			assertTrue(snapshot.success);
			assertEquals(2, snapshot.lastIncludedIndex);
			node.apply(3, importPut("applied", "newer"));
			node.save(4, importPut("tail", "last"));
		}

		try (var node = new HeadlessNode(dbHome)) {
			assertEquals(2, node.sequence().getFirstIndex());
			assertEquals(3, node.sequence().getLastApplied(), "保留快照后已落盘的状态机前缀");
			assertEquals(0, node.machine.snapshotLoads, "有效水位应跳过 restore");
			assertEquals(binary("newer"), requireNonNull(node.machine.getBucket()).get(binary("applied")));
			node.sequence().tryApply(node.sequence().readLog(4), 10);
			assertEquals(1, node.machine.importApplies);
			assertEquals(binary("last"), node.machine.getBucket().get(binary("tail")));
		}
	}

	@Test
	public void testLegacyWithoutWatermarkResetsBeforeReplayingLogs() throws Exception {
		try (var node = new HeadlessNode(dbHome)) {
			node.apply(1, initImporting());
			node.apply(2, importPut("applied", "first"));
			deleteWatermark(node);
		}
		try (var node = new HeadlessNode(dbHome)) {
			assertEquals(0, node.sequence().getLastApplied());
			assertNull(requireNonNull(node.machine.getBucket()).get(binary("applied")), "旧格式无快照库先清库，再从日志恢复");
			node.sequence().tryApply(node.sequence().readLog(1), 10);
			node.sequence().tryApply(node.sequence().readLog(2), 10);
			assertEquals(binary("first"), requireNonNull(node.machine.getBucket()).get(binary("applied")));
			assertEquals(2, requireNonNull(node.machine.readAppliedWatermark()).index());
		}
	}

	@Test
	public void testLegacyWithoutWatermarkRestoresCommittedSnapshot() throws Exception {
		try (var node = new HeadlessNode(dbHome)) {
			node.apply(1, initImporting());
			node.apply(2, importPut("base", "snapshot"));
			deleteWatermark(node);
			assertTrue(node.machine.snapshot(Path.of(dbHome, "snapshot.legacy.zip").toString()).success);
			node.apply(3, importPut("suffix", "newer"));
			deleteWatermark(node);
		}
		try (var node = new HeadlessNode(dbHome)) {
			assertEquals(1, node.machine.snapshotLoads, "无水位必须回退已提交快照");
			assertEquals(2, node.sequence().getLastApplied());
			assertNull(node.machine.readAppliedWatermark());
			assertEquals(binary("snapshot"), requireNonNull(node.machine.getBucket()).get(binary("base")));
			assertNull(node.machine.getBucket().get(binary("suffix")), "restore 必须丢弃超前内容");
			node.sequence().tryApply(node.sequence().readLog(3), 10);
			assertEquals(1, node.machine.importApplies);
			assertEquals(binary("newer"), node.machine.getBucket().get(binary("suffix")));
		}
	}

	@Test
	public void testMismatchedTermFallsBackToSnapshot() throws Exception {
		saveSnapshotWithSuffix();
		writeWatermark(3, 9);
		assertSnapshotFallback();
	}

	@Test
	public void testWatermarkBeyondTruncatedLogFallsBackToSnapshot() throws Exception {
		saveSnapshotWithSuffix();
		writeWatermark(4, 1);
		assertSnapshotFallback();
	}

	@Test
	public void testWatermarkBeforeSnapshotBoundaryFallsBackToSnapshot() throws Exception {
		saveSnapshotWithSuffix();
		writeWatermark(0, 0);
		assertSnapshotFallback();
	}

	@Test
	public void testMalformedWatermarkFallsBackToSnapshot() throws Exception {
		saveSnapshotWithSuffix();
		try (var db = new RocksDatabase(Path.of(dbHome, "statemachine").toString())) {
			db.getOrAddTable(WATERMARK_TABLE).put(new byte[]{0}, new byte[]{127});
		}
		assertSnapshotFallback();
	}

	@Test
	public void testIncrementalRecoveryRebuildsLiveTransactions() throws Exception {
		try (var node = new HeadlessNode(dbHome)) {
			node.apply(1, initServing());
			node.apply(2, prepare(101));
			node.apply(3, prepare(202));
			node.apply(4, new LogUndoBatch(202));
			assertTrue(node.machine.getTransactions().containsKey(101L));
			assertFalse(node.machine.getTransactions().containsKey(202L));
		}
		try (var node = new HeadlessNode(dbHome)) {
			assertEquals(4, node.sequence().getLastApplied());
			assertEquals(0, node.machine.snapshotLoads);
			assertEquals(1, node.machine.getTransactions().size(), "未决事务从存活库重建");
			assertEquals(101, node.machine.getTransactions().get(101L).getBatch().getTid());
			assertFalse(node.machine.getTransactions().containsKey(202L));
			assertNull(requireNonNull(node.machine.getBucket()).getTrans().get(transactionKey(202)));
		}
	}

	@Test
	public void testCrossNodeSnapshotKeepsAppliedRequestAndReplacesOldTransactions() throws Exception {
		var request = uniqueImport("source", "committed", System.currentTimeMillis());
		try (var source = new HeadlessNode(dbHome + "/source", SERVER_ID);
			 var target = new HeadlessNode(dbHome + "/target", SERVER_ID + 1)) {
			source.apply(1, initImporting());
			var uniqueLog = new LogImportBatch(request);
			uniqueLog.setRpcResult(RPC_RESULT);
			var holder = source.save(2, uniqueLog);
			source.sequence().tryApply(source.sequence().readLog(holder.getIndex()), 1);
			var activate = new Zeze.Builtin.Dbh2.ActivateBucket();
			activate.Argument.setMigrationId(MIGRATION_ID);
			activate.Argument.setSourceTerm(1L);
			activate.Argument.setMeta(defaultMeta());
			source.apply(3, new Zeze.Dbh2.LogActivateBucket(activate));
			source.apply(4, prepare(101));
			source.apply(5, prepare(202));
			source.apply(6, new LogUndoBatch(202));
			assertAppliedRequest(source, request);
			assertEquals(6, requireNonNull(source.machine.readAppliedWatermark()).index());
			assertTrue(source.machine.snapshot(Path.of(dbHome, "snapshot.cross-node.zip").toString()).success);

			target.apply(1, initServing());
			target.apply(2, prepare(303));
			target.apply(3, prepare(404));
			assertTrue(target.machine.getTransactions().containsKey(404L));
			target.machine.loadSnapshot(source.sequence().getCommittedSnapshotFile());

			assertAppliedRequest(target, request);
			assertEquals(binary("committed"), requireNonNull(target.machine.getBucket()).get(binary("source")));
			assertEquals(6, requireNonNull(target.machine.readAppliedWatermark()).index());
			assertEquals(1, target.machine.getTransactions().size());
			assertTrue(target.machine.getTransactions().containsKey(101L));
			assertFalse(target.machine.getTransactions().containsKey(404L));
			assertFalse(target.machine.getTransactions().containsKey(303L));
		}
	}

	@Test
	public void testProcessDeathBeforeBatchCommitKeepsPreviousStateAndReplaysTail() throws Exception {
		var createTime = System.currentTimeMillis();
		runCrashProcess("before-commit", createTime, "import");
		var request = uniqueImport("crash-tail", "new", createTime);
		try (var node = new HeadlessNode(dbHome)) {
			assertEquals(2, node.sequence().getLastApplied(), "未提交批次不得推进水位");
			assertEquals(2, requireNonNull(node.machine.readAppliedWatermark()).index());
			assertEquals(binary("first"), requireNonNull(node.machine.getBucket()).get(binary("base")));
			assertNull(node.machine.getBucket().get(binary("crash-tail")), "业务数据和终态不能先于水位提交");
			assertNull(node.machine.getUniqueAppliedStub(request));
			node.sequence().tryApply(node.sequence().readLog(3), 10);
			assertEquals(1, node.machine.importApplies);
			assertEquals(binary("new"), requireNonNull(node.machine.getBucket()).get(binary("crash-tail")));
			assertEquals(3, requireNonNull(node.machine.readAppliedWatermark()).index());
			assertAppliedRequest(node, request);
		}
	}

	@Test
	public void testProcessDeathAfterBatchCommitSkipsAlreadyAppliedTailAndKeepsResult() throws Exception {
		var createTime = System.currentTimeMillis();
		runCrashProcess("after-commit", createTime, "import");
		var request = uniqueImport("crash-tail", "new", createTime);
		try (var node = new HeadlessNode(dbHome)) {
			assertEquals(3, node.sequence().getLastApplied(), "批次提交后尚未推进内存 lastApplied 也应恢复到水位");
			assertEquals(3, requireNonNull(node.machine.readAppliedWatermark()).index());
			assertEquals(binary("new"), requireNonNull(node.machine.getBucket()).get(binary("crash-tail")));
			assertAppliedRequest(node, request);
			node.sequence().tryApply(node.sequence().readLog(3), 10);
			assertEquals(0, node.machine.importApplies, "已提交日志不重复应用");
		}
	}

	@Test
	public void testProcessDeathBeforeTransactionCommitRetainsTransactionBlob() throws Exception {
		var createTime = System.currentTimeMillis();
		runCrashProcess("before-commit", createTime, "transaction");
		var request = uniqueCommit(202, createTime);
		try (var node = new HeadlessNode(dbHome)) {
			assertEquals(2, node.sequence().getLastApplied());
			assertEquals(binary("old"), requireNonNull(node.machine.getBucket()).get(binary("crash-transaction")));
			assertNotNull(node.machine.getBucket().getTrans().get(transactionKey(202)), "未提交时事务 blob 必须保留");
			assertTrue(node.machine.getTransactions().containsKey(202L));
			assertNull(node.machine.getUniqueAppliedStub(request));
			node.sequence().tryApply(node.sequence().readLog(3), 10);
			assertEquals(1, node.machine.commitApplies);
			assertEquals(binary("new"), requireNonNull(node.machine.getBucket()).get(binary("crash-transaction")));
			assertNull(requireNonNull(node.machine.getBucket()).getTrans().get(transactionKey(202)));
			assertFalse(node.machine.getTransactions().containsKey(202L));
			assertEquals(3, requireNonNull(node.machine.readAppliedWatermark()).index());
			assertAppliedRequest(node, request);
		}
	}

	@Test
	public void testProcessDeathAfterTransactionCommitKeepsDataDeletionAndResultTogether() throws Exception {
		var createTime = System.currentTimeMillis();
		runCrashProcess("after-commit", createTime, "transaction");
		var request = uniqueCommit(202, createTime);
		try (var node = new HeadlessNode(dbHome)) {
			assertEquals(3, node.sequence().getLastApplied());
			assertEquals(binary("new"), requireNonNull(node.machine.getBucket()).get(binary("crash-transaction")));
			assertNull(requireNonNull(node.machine.getBucket()).getTrans().get(transactionKey(202)));
			assertFalse(node.machine.getTransactions().containsKey(202L));
			assertAppliedRequest(node, request);
			node.sequence().tryApply(node.sequence().readLog(3), 10);
			assertEquals(0, node.machine.commitApplies, "已提交事务不再次应用");
		}
	}

	private static void deleteWatermark(HeadlessNode node) throws Exception {
		requireNonNull(node.machine.getBucket()).getDb().getOrAddTable(WATERMARK_TABLE).delete(new byte[]{0});
	}

	private void writeWatermark(long index, long term) throws Exception {
		var encoded = ByteBuffer.Allocate();
		encoded.WriteLong(index);
		encoded.WriteLong(term);
		try (var db = new RocksDatabase(Path.of(dbHome, "statemachine").toString())) {
			db.getOrAddTable(WATERMARK_TABLE).put(new byte[]{0}, encoded.CopyIf());
		}
	}

	private void saveSnapshotWithSuffix() throws Exception {
		try (var node = new HeadlessNode(dbHome)) {
			node.apply(1, initImporting());
			node.apply(2, importPut("base", "snapshot"));
			assertTrue(node.machine.snapshot(Path.of(dbHome, "snapshot.base.zip").toString()).success);
			node.apply(3, importPut("suffix", "newer"));
		}
	}

	private void assertSnapshotFallback() throws Exception {
		try (var node = new HeadlessNode(dbHome)) {
			assertEquals(1, node.machine.snapshotLoads, "无效水位必须恢复已提交快照");
			assertEquals(2, node.sequence().getLastApplied());
			assertEquals(2, requireNonNull(node.machine.readAppliedWatermark()).index(), "损坏水位由快照中的有效水位替换");
			assertEquals(binary("snapshot"), requireNonNull(node.machine.getBucket()).get(binary("base")));
			assertNull(node.machine.getBucket().get(binary("suffix")));
			node.sequence().tryApply(node.sequence().readLog(3), 10);
			assertEquals(1, node.machine.importApplies);
			assertEquals(binary("newer"), node.machine.getBucket().get(binary("suffix")));
			assertEquals(3, requireNonNull(node.machine.readAppliedWatermark()).index());
		}
	}

	private static BBucketMeta.Data defaultMeta() {
		var meta = new BBucketMeta.Data();
		meta.setBucketId(1L);
		meta.setEpoch(1L);
		meta.setDatabaseName("db");
		meta.setTableName("t");
		meta.setKeyFirst(Binary.Empty);
		meta.setKeyLast(Binary.Empty);
		return meta;
	}

	private static LogInitBucket initImporting() {
		var req = new InitBucket();
		req.Argument.setMeta(defaultMeta());
		req.Argument.setMigrationId(MIGRATION_ID);
		return new LogInitBucket(req);
	}

	private static LogInitBucket initServing() {
		var req = new InitBucket();
		req.Argument.setMeta(defaultMeta());
		req.Argument.setMigrationId(0L);
		return new LogInitBucket(req);
	}

	private static LogPrepareBatch prepare(long tid) {
		var request = new PrepareBatch();
		request.Argument.setDatabase("db");
		request.Argument.setTable("t");
		request.Argument.setExpectedBucketId(1L);
		request.Argument.setExpectedEpoch(1L);
		request.Argument.getBatch().setTid(tid);
		return new LogPrepareBatch(request);
	}

	private static byte[] transactionKey(long tid) {
		var key = ByteBuffer.Allocate();
		key.WriteLong(tid);
		return key.CopyIf();
	}

	private static ImportBatch uniqueImport(String key, String value, long createTime) {
		var request = new ImportBatch();
		request.Argument.setMigrationId(MIGRATION_ID);
		request.Argument.setSourceTerm(1L);
		request.Argument.getPuts().put(binary(key), binary(value));
		request.getUnique().setClientId(CLIENT_ID);
		request.getUnique().setRequestId(1);
		request.setCreateTime(createTime);
		return request;
	}

	private static CommitBatch uniqueCommit(long tid, long createTime) {
		var request = new CommitBatch();
		request.Argument.setTid(tid);
		request.getUnique().setClientId(CLIENT_ID);
		request.getUnique().setRequestId(1);
		request.setCreateTime(createTime);
		return request;
	}

	private static void assertAppliedRequest(HeadlessNode node, RaftRpc<?, ?> request) throws Exception {
		var state = node.sequence().tryGetRequestState(request);
		assertNotNull(state);
		assertTrue(state.isApplied(), "重发请求必须命中跨重启/快照保留的已应用终态");
		assertEquals(RPC_RESULT, state.getRpcResult(), "重发必须取回第一次提交的应答");
	}

	private void runCrashProcess(String phase, long createTime, String operation) throws Exception {
		var home = Path.of(dbHome).toAbsolutePath();
		Files.createDirectories(home);
		var argumentFile = home.resolve("crash.args");
		var output = home.resolve("crash.output");
		Files.writeString(argumentFile, "-ea\n-cp\n" + quoteArgument(childClasspath()) + "\n"
						+ CrashLauncher.class.getName() + "\n" + quoteArgument(home.toString()) + "\n"
						+ phase + "\n" + createTime + "\n" + operation + "\n",
				Charset.forName(System.getProperty("native.encoding", "UTF-8")));
		var javaCommand = ProcessHandle.current().info().command().orElse("java");
		var process = new ProcessBuilder(javaCommand, "@" + argumentFile)
				.redirectErrorStream(true).redirectOutput(output.toFile()).start();
		try {
			assertTrue(process.waitFor(30, TimeUnit.SECONDS), "崩溃子进程必须在限时内结束");
			assertEquals(137, process.exitValue(), "子进程必须到达指定 halt 点：\n"
					+ Files.readString(output, StandardCharsets.UTF_8));
		} finally {
			if (process.isAlive()) {
				process.destroyForcibly();
				process.waitFor(10, TimeUnit.SECONDS);
			}
		}
	}

	private static String childClasspath() throws Exception {
		var paths = new LinkedHashSet<String>();
		for (var loader = TestDbh2IncrementalRecover.class.getClassLoader(); loader != null; loader = loader.getParent()) {
			if (loader instanceof URLClassLoader urls) {
				for (var url : urls.getURLs()) {
					if (url.getProtocol().equals("file"))
						paths.add(Path.of(url.toURI()).toAbsolutePath().toString());
				}
			}
		}
		for (var path : System.getProperty("java.class.path").split(java.util.regex.Pattern.quote(File.pathSeparator)))
			paths.add(Path.of(path).toAbsolutePath().toString());
		return String.join(File.pathSeparator, paths);
	}

	private static String quoteArgument(String argument) {
		return '"' + argument.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
	}

	private static Binary binary(String value) {
		return new Binary(value.getBytes(StandardCharsets.UTF_8));
	}

	private static LogImportBatch importPut(String key, String value) {
		var request = new ImportBatch();
		request.Argument.setMigrationId(MIGRATION_ID);
		request.Argument.setSourceTerm(1L);
		request.Argument.getPuts().put(binary(key), binary(value));
		return new LogImportBatch(request);
	}

	private static final class CountingStateMachine extends Dbh2StateMachine {
		private int snapshotLoads;
		private int importApplies;
		private int commitApplies;
		private @Nullable String crashPhase;
		private @Nullable String crashOperation;

		private CountingStateMachine() {
			super(null);
		}

		@Override
		public void loadSnapshot(String path) throws Exception {
			snapshotLoads++;
			super.loadSnapshot(path);
		}

		@Override
		public long importBatch(BImportBatch.Data arg) {
			importApplies++;
			long rc = super.importBatch(arg);
			if ("before-commit".equals(crashPhase) && "import".equals(crashOperation))
				Runtime.getRuntime().halt(137);
			return rc;
		}

		@Override
		public void commitBatch(long tid) {
			commitApplies++;
			super.commitBatch(tid);
			if ("before-commit".equals(crashPhase) && "transaction".equals(crashOperation))
				Runtime.getRuntime().halt(137);
		}

		@Override
		public void apply(RaftLog holder) throws Exception {
			super.apply(holder);
			if ("after-commit".equals(crashPhase))
				Runtime.getRuntime().halt(137);
		}
	}

	private static final class HeadlessNode implements AutoCloseable {
		private final CountingStateMachine machine = new CountingStateMachine();
		private final Raft raft;

		private HeadlessNode(String dbHome) throws Exception {
			this(dbHome, SERVER_ID);
		}

		private HeadlessNode(String dbHome, int serverId) throws Exception {
			machine.setWriteOptions(RocksDatabase.getSyncWriteOptions());
			raft = new Raft(machine, RaftTestConfig.raftName(serverId),
					RaftTestConfig.newRaftConfig(serverId, dbHome), new Config());
			machine.openBucket();
		}

		private LogSequence sequence() {
			return raft.getLogSequence();
		}

		private RaftLog save(long index, Log log) throws Exception {
			var holder = new RaftLog(1, index, log);
			sequence().saveLog(holder);
			return holder;
		}

		private void apply(long index, Log log) throws Exception {
			sequence().tryApply(save(index, log), 1);
		}

		@Override
		public void close() throws Exception {
			try {
				raft.shutdown();
			} finally {
				machine.close();
			}
		}
	}

	/** 真进程死亡演员：不关闭 RocksDB、不调用 shutdown hook，在应用批次的两侧退出。 */
	public static final class CrashLauncher {
		public static void main(String[] args) throws Exception {
			Task.tryInitThreadPool();
			var operation = args[3];
			HeadlessNode node;
			Log log;
			if (operation.equals("transaction")) {
				try (var initial = new HeadlessNode(args[0])) {
					initial.apply(1, initImporting());
					initial.apply(2, importPut("crash-transaction", "old"));
					var batch = new BBatch.Data();
					batch.setTid(202);
					batch.getPuts().put(binary("crash-transaction"), binary("new"));
					requireNonNull(initial.machine.getBucket()).getTrans().put(transactionKey(202), ByteBuffer.encode(batch).CopyIf());
				}
				node = new HeadlessNode(args[0]);
				log = new LogCommitBatch(uniqueCommit(202, Long.parseLong(args[2])));
			} else {
				node = new HeadlessNode(args[0]);
				node.apply(1, initImporting());
				node.apply(2, importPut("base", "first"));
				log = new LogImportBatch(uniqueImport("crash-tail", "new", Long.parseLong(args[2])));
			}
			log.setRpcResult(RPC_RESULT);
			node.machine.crashPhase = args[1];
			node.machine.crashOperation = operation;
			node.apply(3, log);
			throw new AssertionError("crash point was not reached");
		}
	}
}
