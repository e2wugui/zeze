package Zeze.Raft;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.BindException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Net.Binary;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Procedure;
import Zeze.Util.Action0;
import Zeze.Util.AtomicOutputFile;
import Zeze.Util.LongHashMap;
import Zeze.Util.Random;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskSpec;
import Zeze.Util.ThreadFactoryWithName;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.rocksdb.RocksDB;
import org.rocksdb.RocksDBException;
import org.jspecify.annotations.Nullable;
import static Zeze.Util.Args.requireValue;

/**
 * Raft 集成测试：进程内模拟多节点集群，随机故障注入（重启网络/重启节点/清日志数据）下
 * 验证计数一致性、选举恢复与 InstallSnapshot。
 */
public class Test {
	private static final Logger logger = LogManager.getLogger(Test.class);

	private String raftConfigFileName = "raft.xml";
	private final ConcurrentHashMap<String, TestRaft> rafts = new ConcurrentHashMap<>();
	private @Nullable Agent agent;
	private final AtomicLong expectCount = new AtomicLong();
	private final LongHashMap<Long> errors = new LongHashMap<>();
	private @Nullable Future<?> snapshotTimer;
	private final ArrayList<FailAction> failActions = new ArrayList<>();
	private boolean running = true;

	private static void logDump(String db, String raftName) throws IOException, RocksDBException {
		RocksDB.loadLibrary();
		// 只读打开 <DbHome>/db 中的 <raftName>.logs 与 <raftName>.rafts 列族。
		var dbPath = Paths.get(db, "db").toString();
		var cfds = RocksDatabase.getCfDescriptors(dbPath);
		var cfhs = new ArrayList<org.rocksdb.ColumnFamilyHandle>(cfds.size());
		try (var r1 = RocksDB.openReadOnly(RocksDatabase.getCommonDbOptions(), dbPath, cfds, cfhs)) {
			var logsName = (raftName + ".logs").getBytes(StandardCharsets.UTF_8);
			var raftsName = (raftName + ".rafts").getBytes(StandardCharsets.UTF_8);
			org.rocksdb.ColumnFamilyHandle logsHandle = null;
			org.rocksdb.ColumnFamilyHandle raftsHandle = null;
			for (int i = 0; i < cfds.size(); i++) {
				var name = cfds.get(i).getName();
				if (Arrays.equals(name, logsName))
					logsHandle = cfhs.get(i);
				else if (Arrays.equals(name, raftsName))
					raftsHandle = cfhs.get(i);
			}
			if (logsHandle == null)
				throw new RocksDBException("column family not found: " + raftName + ".logs");
			final var logs = logsHandle;
			var StateMachine = new TestStateMachine();
			var firstIndex = raftsHandle != null ? r1.get(raftsHandle, LogSequence.makeRaftsKey(2)) : null;
			var snapshot = findDumpSnapshot(db, firstIndex != null ? ByteBuffer.Wrap(firstIndex).ReadLong() : -1);
			if (snapshot != null)
				StateMachine._loadSnapshot(snapshot.toString());
			AtomicOutputFile.writeAtomically(Paths.get(db + ".txt"), dumpFile -> {
				dumpFile.write(String.format("SnapshotCount = %d\n", StateMachine.getCount()).getBytes(StandardCharsets.UTF_8));
				try (var it1 = r1.newIterator(logs, RocksDatabase.getDefaultReadOptions())) {
					for (it1.seekToFirst(); RocksDatabase.isValidOrThrow(it1); it1.next()) {
						var l1 = RaftLog.decode(new Binary(it1.value()), StateMachine::logFactory);
						dumpFile.write(l1.toString().getBytes(StandardCharsets.UTF_8));
						dumpFile.write('\n');
					}
				}
			});
		} finally {
			for (var h : cfhs)
				h.close();
		}
	}

	// firstIndex 指认已提交代，目录中更大的代可能仍是延时提交候选。
	static @Nullable Path findDumpSnapshot(String dbHome, long firstIndex) {
		if (firstIndex >= 0) {
			var committed = Paths.get(dbHome, LogSequence.snapshotFileName + "." + firstIndex);
			if (Files.isRegularFile(committed))
				return committed;
		}
		var legacy = Paths.get(dbHome, LogSequence.snapshotFileName);
		return Files.isRegularFile(legacy) ? legacy : null;
	}

	public void run(String command, String[] args) throws InterruptedException {
		System.out.println(command);
		try {
			_run(command, args);
		} catch (Exception ex) {
			logger.error("Run", ex);
		}
		System.out.println("___________________________________________");
		System.out.println("___________________________________________");
		System.out.println("___________________________________________");
		System.out.println("Press [Ctrl+c] Enter To Exit.");
		System.out.println("___________________________________________");
		System.out.println("___________________________________________");
		System.out.println("___________________________________________");
		synchronized (Thread.currentThread()) {
			Thread.currentThread().wait();
		}
	}

	private void _run(String command, String[] args) throws Exception {
		for (int i = 0; i < args.length; i++) {
			if (args[i].equals("-Config"))
				raftConfigFileName = requireValue(args, ++i, "-Config");
		}

		logger.debug("Start.");

		Thread.setDefaultUncaughtExceptionHandler(
				(t, e) -> logger.fatal("uncaught fatal exception for thread: {}", t.getName(), e));

		Task.initThreadPool(Task.newFixedThreadPool(10, "test"),
				Executors.newScheduledThreadPool(3, new ThreadFactoryWithName("test-sch")));
		var raftConfigStart = RaftConfig.load(raftConfigFileName);

		if (command.equals("RaftDump")) {
			for (var node : raftConfigStart.getNodes().values()) {
				var name = node.getName().replace(':', '_');
				logDump(name, name);
			}
			return;
		}

		var xmlFileName = raftConfigStart.getXmlFileName();
		if (xmlFileName == null)
			throw new IllegalStateException("RaftConfig xmlFileName is not set");
		var xmlFile = Paths.get(xmlFileName);
		for (var node : raftConfigStart.getNodes().values()) {
			// 每个节点使用独立的配置文件副本
			var confPath = Files.createTempFile("", ".xml");
			Files.copy(xmlFile, confPath, StandardCopyOption.REPLACE_EXISTING);
			rafts.computeIfAbsent(node.getName(), nodeName -> new TestRaft(nodeName, confPath.toString()));
		}

		for (var raft : rafts.values())
			raft.requireRaft().getServer().start();

		var testAgent = new Agent("Zeze.Raft.Agent.Test", raftConfigStart);
		agent = testAgent;
		Agent.NetClient client = testAgent.requireClient();
		client.AddFactoryHandle(AddCount.TypeId_, new Service.ProtocolFactoryHandle<>(AddCount::new));
		client.AddFactoryHandle(GetCount.TypeId_, new Service.ProtocolFactoryHandle<>(GetCount::new));
		client.start();

		TaskSpec.ofAction(() -> {
			for (byte[] tmp = new byte[100]; ; ) {
				try {
					//noinspection ResultOfMethodCallIgnored
					System.in.read(tmp);
					var sb = new StringBuilder();
					sb.append(String.format("----------------------------------%s-----------------------------------\n",
							raftConfigStart.getXmlFileName()));
					for (var r : rafts.values()) {
						var l = r.raft != null ? r.raft.getLogSequence() : null;
						sb.append(String.format("%s CommitIndex=%s LastApplied=%s LastIndex=%s Count=%s", r.raftName,
								l != null ? l.getCommitIndex() : null,
								l != null ? l.getLastApplied() : null,
								l != null ? l.getLastIndex() : null,
								r.stateMachine != null ? r.stateMachine.count : null)).append("\n");
					}
					for (var f : failActions)
						sb.append(String.format("%s TestCount=%s", f.name, f.count)).append("\n");
					sb.append(String.format("----------------------------------%s-----------------------------------\n",
							raftConfigStart.getXmlFileName()));
					System.out.println(sb);
				} catch (Exception ex) {
					logger.error("Test._Run", ex);
				}
			}
		}).name("DumpWorker").run();
		try {
			runTrace();
		} finally {
			client.stop();
			if (snapshotTimer != null)
				snapshotTimer.cancel(false);
			for (var raft : rafts.values())
				raft.stopRaft();
		}
	}

	private Agent requireAgent() {
		var a = agent;
		if (a == null)
			throw new IllegalStateException("Test agent is not initialized");
		return a;
	}

	private long getCurrentCount() {
		while (true) {
			try {
				var r = new GetCount();
				requireAgent().sendForWait(r).await();
				if (!r.isTimeout() && r.getResultCode() == 0)
					return r.Result.count;
			} catch (Exception ignored) {
			}
		}
	}

	private void errorsAdd(long resultCode) {
		if (resultCode == 0)
			return;
		if (resultCode == Procedure.RaftApplied)
			return;
		errors.compute(resultCode, (__, n) -> n != null ? n + 1 : 1);
	}

	private long errorsSum() {
		long sum = 0;
		for (var it = errors.iterator(); it.moveToNext(); ) {
			var count = it.value();
			if (count == null)
				throw new IllegalStateException("Missing error count for result code: " + it.key());
			sum += count;
		}
		return sum;
	}

	private String getErrorsString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildString(sb, errors);
		return sb.toString();
	}

	private boolean checkCurrentCount(String stepName) {
		return checkCurrentCount(stepName, true);
	}

	private boolean checkCurrentCount(String stepName, boolean resetExpectCount) {
		var CurrentCount = getCurrentCount();
		var expectCount = this.expectCount.get();
		if (CurrentCount != expectCount) {
			var report = new StringBuilder();
			var level = expectCount != CurrentCount + errorsSum() ? Level.FATAL : Level.INFO;
			report.append(String.format("%n-------------------------------------------"));
			report.append(String.format("%n%s,Expect=%d,Now=%d,Errors=%s",
					stepName, expectCount, CurrentCount, getErrorsString()));
			report.append(String.format("%n-------------------------------------------"));
			logger.log(level, "{}", report.toString());

			if (resetExpectCount) {
				this.expectCount.getAndSet(CurrentCount); // 下一个测试重新开始。
				errors.clear();
			}
			return level == Level.INFO;
		}
		return true;
	}

	private int concurrentAddCount(String stepName, int concurrent) {
		var requests = new ArrayList<AddCount>();
		var tasks = new ArrayList<TaskCompletionSource<?>>();
		for (int i = 0; i < concurrent; ++i) {
			try {
				var req = new AddCount();
				req.setTimeout(3600_000);
				tasks.add(requireAgent().sendForWait(req));
				requests.add(req);
			} catch (Exception e) {
				//发送错误不统计。
			}
		}
		for (TaskCompletionSource<?> task : tasks) {
			task.await();
		}
		for (var request : requests) {
			logger.debug("--------- RESPONSE {} {}", stepName, request);
			if (request.isTimeout())
				errorsAdd(Procedure.Timeout);
			else
				errorsAdd(request.getResultCode());
		}
		return tasks.size();
	}

	@SuppressWarnings("EmptyMethod")
	private void setLogLevel(@SuppressWarnings("unused") Level level) {
	}

	private void testConcurrent(String testName, int count) {
		expectCount.addAndGet(concurrentAddCount(testName, count));
		checkCurrentCount(testName);
	}

	private void randomSnapshotTimer() throws Exception {
		var randIndex = Random.getInstance().nextInt(rafts.size());
		var index = 0;
		for (var test : rafts.values()) {
			if (index++ == randIndex) {
				if (test.raft != null)
					test.raft.getLogSequence().snapshot();
				return;
			}
		}
	}

	public void runTrace() throws Exception {
		// 基本测试
		logger.debug("基本测试");
		requireAgent().sendForWait(new AddCount()).await();
		expectCount.incrementAndGet();
		checkCurrentCount("TestAddCount");

		// 基本并发请求
		logger.debug("基本并发请求");
		setLogLevel(Level.INFO);
		testConcurrent("TestConcurrent", 200);
		setLogLevel(Level.TRACE);

		// 普通节点重启网络一。
		logger.debug("普通节点重启网络一");
		var NotLeaders = getNodeNotLeaders();
		if (!NotLeaders.isEmpty())
			NotLeaders.getFirst().restartNet();
		testConcurrent("TestNormalNodeRestartNet1", 1);

		// 普通节点重启网络二。
		logger.debug("普通节点重启网络二");
		if (NotLeaders.size() > 1) {
			NotLeaders.get(0).restartNet();
			NotLeaders.get(1).restartNet();
		}
		testConcurrent("TestNormalNodeRestartNet2", 1);

		// Leader节点重启网络。
		logger.debug("Leader节点重启网络");
		getLeader().restartNet();
		testConcurrent("TestLeaderNodeRestartNet", 1);

		// Leader节点重启网络，触发选举。
		logger.debug("Leader节点重启网络，【选举】");
		{
			var leader = getLeader();
			var leaderRaft = leader.requireRaft();
			leaderRaft.getServer().stop();
			TaskSpec.ofAction(leaderRaft.getServer()::start)
					.schedule(leaderRaft.getRaftConfig().getElectionTimeoutMax());
		}
		testConcurrent("TestLeaderNodeRestartNet_NewVote", 1);

		// 普通节点重启一。
		logger.debug("普通节点重启一");
		NotLeaders = getNodeNotLeaders();
		if (!NotLeaders.isEmpty()) {
			NotLeaders.getFirst().stopRaft();
			NotLeaders.getFirst().startRaft();
		}
		testConcurrent("TestNormalNodeRestartRaft1", 1);

		// 普通节点重启二。
		logger.debug("普通节点重启二");
		if (NotLeaders.size() > 1) {
			NotLeaders.get(0).stopRaft();
			NotLeaders.get(1).stopRaft();
			NotLeaders.get(0).startRaft();
			NotLeaders.get(1).startRaft();
		}
		testConcurrent("TestNormalNodeRestartRaft2", 1);

		// Leader节点重启。
		logger.debug("Leader节点重启");
		{
			var leader = getLeader();
			var StartDelay = leader.requireRaft().getRaftConfig().getElectionTimeoutMax();
			leader.stopRaft();
			TaskSpec.ofAction(leader::startRaft).schedule(StartDelay);
		}
		testConcurrent("TestLeaderNodeRestartRaft", 1);

		// Snapshot & Load
		{
			var leader = getLeader();
			leader.requireRaft().getLogSequence().snapshot();
			leader.stopRaft();
			leader.startRaft();
		}

		// InstallSnapshot;

		logger.fatal(">>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>");
		logger.fatal(">>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>");
		logger.fatal(">>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>>");

		snapshotTimer = TaskSpec.ofAction(this::randomSnapshotTimer).schedulePeriodNow(60 * 1000, 60 * 1000);

		setLogLevel(Level.INFO);

		failActions.add(new FailAction("RestartNet1", () ->
		{
			var rafts = shuffleRafts();
			rafts[0].restartNet();
		}));
		failActions.add(new FailAction("RestartNet2", () ->
		{
			var rafts = shuffleRafts();
			rafts[0].restartNet();
			rafts[1].restartNet();
		}));
		failActions.add(new FailAction("RestartNet3", () ->
		{
			var rafts = shuffleRafts();
			rafts[0].restartNet();
			rafts[1].restartNet();
			rafts[2].restartNet();
		}));
		failActions.add(new FailAction("RestartLeaderNetForVote", () ->
		{
			var leader = getLeader();
			var leaderRaft = leader.requireRaft();
			leaderRaft.getServer().stop();
			// 等待触发重新选举
			Thread.sleep(leaderRaft.getRaftConfig().getElectionTimeoutMax());
			leaderRaft.getServer().start();
		}));
		failActions.add(new FailAction("RestartRaft1", () ->
		{
			var rafts = shuffleRafts();
			rafts[0].stopRaft();
			rafts[0].startRaft();
		}));
		failActions.add(new FailAction("RestartRaft2", () ->
		{
			var rafts = shuffleRafts();
			rafts[0].stopRaft();
			rafts[1].stopRaft();
			rafts[0].startRaft();
			rafts[1].startRaft();
		}));
		failActions.add(new FailAction("RestartRaft3", () ->
		{
			var rafts = shuffleRafts();
			rafts[0].stopRaft();
			rafts[1].stopRaft();
			rafts[2].stopRaft();
			rafts[0].startRaft();
			rafts[1].startRaft();
			rafts[2].startRaft();
		}));
		failActions.add(new FailAction("RestartLeaderRaftForVote", () ->
		{
			var leader = getLeader();
			var startVoteDelay = leader.requireRaft().getRaftConfig().getElectionTimeoutMax();
			leader.stopRaft();
			// 等待触发重新选举
			Thread.sleep(startVoteDelay);
			leader.startRaft();
		}));
		var InstallSnapshotCleanNode = rafts.values().iterator().next(); // 固定清理目标节点
		failActions.add(new FailAction("InstallSnapshot Clean One Node Data", () ->
		{
			for (var test : rafts.values()) {
				test.stopRaft(); // 先停止，这样才能强制启动安装。
				test.startRaft(test == InstallSnapshotCleanNode);
			}
		}));
		// 启动后台故障注入任务
		TaskSpec.ofAction(this::randomTriggerFailActions).name("RandomTriggerFailActions").run();
		var testName = "RealConcurrentDoRequest";
		var lastExpectCount = expectCount.get();
		while (true) {
			expectCount.addAndGet(concurrentAddCount(testName, 20));
			if (expectCount.get() - lastExpectCount > 20 * 5) {
				lastExpectCount = expectCount.get();
				if (!check(testName))
					break;
			}
		}
		running = false;
		setLogLevel(Level.DEBUG);
		checkCurrentCount("Final Check!!!");
	}

	private boolean check(String testName) throws InterruptedException {
		int tryCount = 2;
		for (int i = 0; i < tryCount; ++i) {
			var check = checkCurrentCount(testName, false);
			logger.info("""

							++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++
							++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++
							Check={} Step={} ExpectCount={} Errors={}
							++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++
							++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++++""",
					check, i, expectCount.get(), getErrorsString());
			if (check)
				return true;
			if (i < tryCount - 1)
				Thread.sleep(10000);
		}
		return false;
	}

	private static class FailAction {
		final String name;
		final Action0 action;
		long count;

		FailAction(String name, Action0 action) {
			this.name = name;
			this.action = action;
		}

		@Override
		public String toString() {
			return name + "=" + count;
		}
	}

	private void waitExpectCountGrow(@SuppressWarnings("SameParameterValue") long growing) throws InterruptedException {
		long oldTaskCount = expectCount.get();
		//noinspection ConditionalBreakInInfiniteLoop
		while (true) {
			//noinspection BusyWait
			Thread.sleep(10);
			if (expectCount.get() - oldTaskCount > growing)
				break;
		}
	}

	@SuppressWarnings("ConstantConditions") // 保留故障注入测试中的防御性空检查
	private void randomTriggerFailActions() throws Exception {
		while (running) {
			var fa = failActions.get(Random.getInstance().nextInt(failActions.size()));
			{
				logger.fatal("___________________________ {} _____________________________", fa.name);
				try {
					fa.action.run();
					fa.count++;
				} catch (Exception ex) {
					logger.error("FailAction {}", fa.name, ex);
					System.out.println("___________________________________________");
					System.out.println("___________________________________________");
					System.out.println("___________________________________________");
					System.out.println("Press [y] Enter To Exit.");
					System.out.println("___________________________________________");
					System.out.println("___________________________________________");
					System.out.println("___________________________________________");
					for (var raft : rafts.values()) {
						if (raft.raft != null && raft.raft.getLogSequence() != null) {
							raft.raft.isShutdown = true;
							raft.raft.getLogSequence().close();
						}
					}
					System.exit(-1);
				}
				// 等待失败的节点恢复正常并且服务了一些请求。
				// 由于一个follower失败时，请求处理是能持续进行的，这个等待可能不够。
				waitExpectCountGrow(110);
			}
		}
		var sb = new StringBuilder();
		ByteBuffer.BuildString(sb, failActions);
		logger.fatal("{}", sb.toString());
	}

	private TestRaft getLeader() throws InterruptedException {
		while (true) {
			for (var raft : rafts.values()) {
				if (raft.raft != null && raft.raft.isLeader())
					return raft;
			}
			//noinspection BusyWait
			Thread.sleep(1000);
		}
	}

	private ArrayList<TestRaft> getNodeNotLeaders() {
		var NotLeader = new ArrayList<TestRaft>();
		for (var raft : rafts.values()) {
			var r = raft.raft;
			if (r != null && !r.isLeader())
				NotLeader.add(raft);
		}
		return NotLeader;
	}

	private TestRaft[] shuffleRafts() {
		return Random.shuffle(rafts.values().toArray(new TestRaft[0]));
	}

	public static final class AddCount extends RaftRpc<EmptyBean, BCountResult> {
		public static final int ProtocolId_ = Bean.hash32(AddCount.class.getName());
		public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL;

		static {
			register(TypeId_, AddCount.class);
		}

		public AddCount() {
			Argument = EmptyBean.instance;
			Result = new BCountResult();
		}

		@Override
		public int getModuleId() {
			return 0;
		}

		@Override
		public int getProtocolId() {
			return ProtocolId_;
		}
	}

	public static final class BCountResult extends Bean {
		private long count;

		public long getCount() {
			return count;
		}

		public void setCount(long value) {
			count = value;
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteLong(count);
		}

		@Override
		public void decode(IByteBuffer bb) {
			count = bb.ReadLong();
		}

		@Override
		public String toString() {
			return "Count=" + count;
		}
	}

	public static final class GetCount extends RaftRpc<EmptyBean, BCountResult> {
		public static final int ProtocolId_ = Bean.hash32(GetCount.class.getName());
		public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL;

		static {
			register(TypeId_, GetCount.class);
		}

		public GetCount() {
			Argument = EmptyBean.instance;
			Result = new BCountResult();
		}

		@Override
		public int getModuleId() {
			return 0;
		}

		@Override
		public int getProtocolId() {
			return ProtocolId_;
		}
	}

	public static class TestStateMachine extends StateMachine {
		private long count;

		public TestStateMachine() {
			addFactory(AddCount.TypeId_, () -> new AddCount(null));
		}

		public long getCount() {
			return count;
		}

		@Override
		public long getDebugCount() {
			return count;
		}

		public void setCount(long value) {
			count = value;
		}

		public void addCountAndWait(Test.AddCount req) {
			req.Result.count = count;
			requireRaft().appendLog(new AddCount(req), req.Result);
		}

		public static final class AddCount extends Log {
			public static final int TypeId_ = Bean.hash32(AddCount.class.getName());

			@Override
			public long typeId() {
				return TypeId_;
			}

			public AddCount(@Nullable IRaftRpc req) {
				super(req);
			}

			@Override
			public void apply(RaftLog holder, StateMachine stateMachine) {
				TestStateMachine tsm = (TestStateMachine)stateMachine;
				tsm.setCount(tsm.getCount() + 1);
			}

			@Override
			public void encode(ByteBuffer bb) {
				super.encode(bb);
			}

			@Override
			public void decode(IByteBuffer bb) {
				super.decode(bb);
			}
		}

		public void _loadSnapshot(String path) throws IOException {
			try (var file = new FileInputStream(path)) {
				var bytes = new byte[1024];
				int rc = file.read(bytes);
				count = ByteBuffer.Wrap(bytes, rc).ReadLong();
			}
		}

		@Override
		public void loadSnapshot(String path) throws IOException {
			_loadSnapshot(path);
			logger.info("{} LoadSnapshot Count={}", requireRaft().getName(), count);
		}

		// 非重入，由调用者保证串行调用。
		@Override
		@SuppressWarnings("ConstantConditions") // 保留故障注入测试中的防御性空检查
		public SnapshotResult snapshot(String path) throws IOException, RocksDBException {
			SnapshotResult result = new SnapshotResult();
			getRaft().lock();
			try {
				if (getRaft().getLogSequence() != null) {
					var lastAppliedLog = getRaft().getLogSequence().lastAppliedLogTermIndex();
					if (lastAppliedLog != null) {
						result.lastIncludedIndex = lastAppliedLog.getIndex();
						result.lastIncludedTerm = lastAppliedLog.getTerm();
						var bb = ByteBuffer.Allocate();
						logger.info("{} Snapshot Count={}", getRaft().getName(), count);
						bb.WriteLong(count);
					AtomicOutputFile.writeAtomically(Paths.get(path),
							file -> file.write(bb.Bytes, bb.ReadIndex, bb.size()));
						getRaft().getLogSequence().commitSnapshot(path, result.lastIncludedIndex);
						result.success = true;
					}
				}
			} finally {
				getRaft().unlock();
			}
			return result;
		}
	}

	public static class TestRaft extends ReentrantLock {
		private @Nullable Raft raft;
		private @Nullable TestStateMachine stateMachine;
		private final String raftConfigFileName;
		private final String raftName;

		public TestRaft(String raftName, String raftConfigFileName) {
			this.raftName = raftName;
			this.raftConfigFileName = raftConfigFileName;
			try {
				startRaft(true);
			} catch (Exception e) {
				logger.error("TestRaft.TestRaft", e);
			}
		}

		public @Nullable Raft getRaft() {
			return raft;
		}

		Raft requireRaft() {
			var r = raft;
			if (r == null)
				throw new IllegalStateException("TestRaft raft is not initialized: " + raftName);
			return r;
		}

		public @Nullable TestStateMachine getStateMachine() {
			return stateMachine;
		}

		TestStateMachine requireStateMachine() {
			var sm = stateMachine;
			if (sm == null)
				throw new IllegalStateException("TestRaft stateMachine is not initialized: " + raftName);
			return sm;
		}

		public String getRaftConfigFileName() {
			return raftConfigFileName;
		}

		public String getRaftName() {
			return raftName;
		}

		// 清理节点的 Raft 日志与快照数据（须在节点停止后调用），用于故障注入触发 InstallSnapshot；
		// 按列族精确删除 .logs/.rafts，保留 unique 去重表与状态机数据。
		static void resetLogData(String dbHome, String raftName) throws Exception {
			// 按前缀清理全部快照相关文件（含各代及临时文件）。
			var dbHomeFiles = new File(dbHome).listFiles();
			if (dbHomeFiles != null) {
				for (var file : dbHomeFiles) {
					if (file.isFile() && file.getName().startsWith(LogSequence.snapshotFileName))
						LogSequence.deletedDirectoryAndCheck(file);
				}
			}
			var dbDir = new File(dbHome, "db");
			if (dbDir.isDirectory()) {
				try (var db = new RocksDatabase(dbDir.getPath())) {
					db.dropTable(raftName + ".logs");
					db.dropTable(raftName + ".rafts");
				}
			}
			// 兼容清理旧版独立目录（现行布局下为空操作）。
			LogSequence.deletedDirectoryAndCheck(new File(dbHome, "logs"));
			LogSequence.deletedDirectoryAndCheck(new File(dbHome, "rafts"));
		}

		public void restartNet() throws Exception {
			logger.debug("Raft.Net {} Restart ...", raftName);
			try {
				if (raft != null)
					raft.getServer().stop();
				if (raft != null) {
					for (int i = 0; ; ) {
						try {
							raft.getServer().start();
							break;
						} catch (Exception e) {
							if (!(e instanceof BindException) && !(e.getCause() instanceof BindException) || ++i > 30)
								throw e;
							//noinspection BusyWait
							Thread.sleep(100); // 稍等一小会,上个ServerSocket还没真正关闭
						}
					}
				}
			} catch (Exception e) {
				logger.error("RestartNet exception", e);
				throw e;
			}
		}

		public void stopRaft() throws Exception {
			lock();
			try {
				logger.debug("Raft {} Stop ...", raftName);
				// 在同一个进程中，没法模拟进程退出；
				// RocksDb需要关闭，否则重启会失败。
				if (raft != null) {
					raft.shutdown();
					raft = null;
				}
			} finally {
				unlock();
			}
		}

		public void startRaft() throws Exception {
			startRaft(false);
		}

		public void startRaft(boolean resetLog) throws Exception {
			lock();
			try {
				if (raft != null) {
					raft.getServer().start();
					return;
				}
				logger.debug("Raft {} Start ...", raftName);
				stateMachine = new TestStateMachine();

				var raftConfig = RaftConfig.load(raftConfigFileName);
				raftConfig.setUniqueRequestExpiredDays(1);
				raftConfig.setDbHome(Paths.get(raftName.replace(':', '_')).toString());
				if (resetLog) {
					logger.warn("""

							------------------------------------------------
							- Reset Log {} -
							------------------------------------------------""", raftConfig.getDbHome());
					resetLogData(raftConfig.getDbHome(), raftName);
				}
				Files.createDirectories(Paths.get(raftConfig.getDbHome()));

				raft = new Raft(stateMachine, raftName, raftConfig);
				raft.getServer().AddFactoryHandle(AddCount.TypeId_,
						new Service.ProtocolFactoryHandle<>(AddCount::new, this::processAddCount));
				raft.getServer().AddFactoryHandle(GetCount.TypeId_,
						new Service.ProtocolFactoryHandle<>(GetCount::new, this::processGetCount));
				raft.getServer().start();
			} finally {
				unlock();
			}
		}

		private long processAddCount(AddCount r) {
			if (!requireRaft().isLeader())
				return Procedure.RaftRetry; // 快速失败

			TestStateMachine sm = requireStateMachine();
			sm.lock();
			try {
				sm.addCountAndWait(r);
				r.SendResultCode(0);
			} finally {
				sm.unlock();
			}
			return Procedure.Success;
		}

		@SuppressWarnings("SameReturnValue")
		private long processGetCount(GetCount r) {
			var sm = requireStateMachine();
			sm.lock();
			try {
				r.Result.count = sm.count;
				r.SendResult();
			} finally {
				sm.unlock();
			}
			return Procedure.Success;
		}
	}

	public static void main(String[] args) throws InterruptedException {
		String command = "";
		for (int i = 0; i < args.length; i++) {
			if (args[i].equals("-c"))
				command = requireValue(args, ++i, "-c");
		}
		switch (command) {
		case "RaftTest":
		case "RaftDump":
			new Test().run(command, args);
			break;
		default:
			System.out.println("java Zeze.Raft.Test -c RaftTest -Config raft.xml");
			System.out.println("java Zeze.Raft.Test -c RaftDump -Config raft.xml");
		}
	}
}
