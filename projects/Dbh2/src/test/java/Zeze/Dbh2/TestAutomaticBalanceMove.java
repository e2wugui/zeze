package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Dbh2.Master.Master;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.Action0;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(90)
public class TestAutomaticBalanceMove {
	private static final int INITIAL_KEYS = 16;
	private final Dbh2TestEnv env = new Dbh2TestEnv();
	private BBucketMeta.Data original;
	private Dbh2 leader;

	private MasterTable.Data topology() {
		return env.managers.getFirst().getMasterAgent().getBuckets("dbh2TestDb", "table0");
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Dbh2> buckets(Dbh2Manager manager) throws Exception {
		var field = Dbh2Manager.class.getDeclaredField("dbh2s");
		field.setAccessible(true);
		return (Map<String, Dbh2>)field.get(manager);
	}

	private static ByteBuffer key(int i) {
		return ByteBuffer.Wrap(new byte[]{(byte)i});
	}

	@BeforeEach
	void setup() throws Exception {
		env.prepareNewEnvironment();
		try (var tx = requireNonNull(env.database).beginTransaction()) {
			for (int i = 0; i < INITIAL_KEYS; i++)
				env.tables.getFirst().replace(tx, key(i), env.value);
			tx.commit();
		}
		original = topology().getBuckets().firstEntry().getValue();
		var names = RaftConfig.loadFromString(original.getRaftConfig()).getSortedNames();
		for (var manager : env.managers) {
			var bucket = requireNonNull(buckets(manager).get(names));
			if (bucket.getRaft().isLeaderReady())
				leader = bucket;
		}
		assertNotNull(leader);
	}

	@AfterEach
	void close() throws Exception {
		env.stopAll();
	}

	private void waitForWorker() throws Exception {
		var field = Dbh2.class.getDeclaredField("migrationRunning");
		field.setAccessible(true);
		var running = (AtomicBoolean)field.get(leader);
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
		while (running.get()) {
			assertTrue(System.nanoTime() < deadline, "migration worker did not finish");
			Thread.sleep(20);
		}
	}

	private void checkData() throws Exception {
		for (int i = 0; i < INITIAL_KEYS; i++)
			assertEquals(env.value, env.tables.getFirst().find(key(i)));
	}

	private int addFourthManager() throws Exception {
		int port;
		try (var socket = new ServerSocket(0)) {
			port = socket.getLocalPort();
		}
		var config = env.managerHome(3).resolveSibling("fourth.xml");
		Files.writeString(config, Files.readString(Path.of("zeze2.xml")).replace("7785", Integer.toString(port)));
		var manager = new Dbh2Manager(env.managerHome(3).toString(), config.toString());
		env.managers.add(manager);
		manager.start();
		assertEquals(4, requireNonNull(env.master).getMaster().shadowReadyManager().length);
		return port;
	}

	private void pollLoad() throws Exception {
		// 只模拟最近一分钟的操作计数。四个桶约 3000 + 3 * 2500，超过 9600 且都低于 4000。
		var manager = requireNonNull(leader.getManager());
		var lastReport = Dbh2StateMachine.class.getDeclaredField("lastReportNanos");
		lastReport.setAccessible(true);
		assertEquals(4, buckets(manager).size());
		for (var bucket : buckets(manager).values()) {
			var sm = bucket.getStateMachine();
			sm.setLoadSwitch(true);
			lastReport.setLong(sm, System.nanoTime() - TimeUnit.SECONDS.toNanos(60));
			sm.counterGet.addAndGet((bucket == leader ? 3000L : 2500L) * 60 * 100);
		}
		var monitor = Dbh2Manager.class.getDeclaredMethod("loadMonitor");
		monitor.setAccessible(true);
		monitor.invoke(manager);
		waitForWorker();
	}

	@Test
	void incompleteSamplesRevokeBalanceOnlyUntilNextValidReport() throws Exception {
		int port = addFourthManager();
		var manager = env.managers.getLast();
		var replicas = buckets(manager);
		var entry = java.util.Arrays.stream(requireNonNull(env.master).getMaster().shadowReadyManager())
				.filter(m -> m.data.getPort() == port).findFirst().orElseThrow();
		var reported = Master.Manager.class.getDeclaredField("loadReported");
		reported.setAccessible(true);
		var monitor = Dbh2Manager.class.getDeclaredMethod("loadMonitor");
		monitor.setAccessible(true);
		monitor.invoke(manager);
		assertTrue(reported.getBoolean(entry));
		assertEquals(0, entry.load);

		// 用真实的注册连接上报，固定桶的状态和样本，避免心跳改变测试中的统计开关。
		var replica = mock(Dbh2.class);
		var sm = mock(Dbh2StateMachine.class);
		var bucket = mock(Bucket.class);
		when(replica.getRaft()).thenReturn(leader.getRaft());
		when(replica.getStateMachine()).thenReturn(sm);
		when(replica.getDbh2Config()).thenReturn(new Dbh2Config());
		when(sm.getBucket()).thenReturn(bucket);
		when(sm.getTransactions()).thenReturn(new java.util.concurrent.ConcurrentHashMap<>());
		when(sm.sampleLoad()).thenReturn(new Dbh2StateMachine.LoadSample(bucket, false, 0));
		replicas.put("sample", replica);
		try {
			for (var state : Bucket.State.values()) {
				when(bucket.getState()).thenReturn(state);
				monitor.invoke(manager);
				boolean inactive = state == Bucket.State.UNINITIALIZED || state == Bucket.State.IMPORTING
						|| state == Bucket.State.DEAD;
				assertEquals(inactive, reported.getBoolean(entry), state.name());
			}
			verify(replica, times(2)).resumeMigrationIfNeeded();
			when(bucket.getState()).thenReturn(Bucket.State.SERVING);
			when(sm.sampleLoad()).thenReturn(new Dbh2StateMachine.LoadSample(bucket, true, 100));
			monitor.invoke(manager);
			assertTrue(reported.getBoolean(entry));
			assertEquals(100, entry.load);

			var broken = mock(Dbh2.class);
			when(broken.getRaft()).thenReturn(leader.getRaft());
			when(broken.getStateMachine()).thenThrow(new IllegalStateException("sample failed"));
			replicas.put("broken", broken);
			when(sm.sampleLoad()).thenReturn(new Dbh2StateMachine.LoadSample(bucket, true, 5_000));
			monitor.invoke(manager);
			assertFalse(reported.getBoolean(entry));
			assertEquals(100, entry.load);
			verify(replica).tryStartMigration(false);
			replicas.remove("broken");
			when(sm.sampleLoad()).thenReturn(new Dbh2StateMachine.LoadSample(bucket, true, 0));
			monitor.invoke(manager);
			assertTrue(reported.getBoolean(entry));
			assertEquals(0, entry.load);
		} finally {
			replicas.remove("broken");
			replicas.remove("sample");
		}
	}

	@Test
	void followerHeartbeatsPreserveAppliedWritesUntilLoadSample() throws Exception {
		var names = RaftConfig.loadFromString(original.getRaftConfig()).getSortedNames();
		var other = env.managers.stream().filter(m -> m != leader.getManager()).findFirst().orElseThrow();
		var follower = requireNonNull(buckets(other).get(names));
		var raft = follower.getRaft();
		var sm = follower.getStateMachine();
		var field = Dbh2StateMachine.class.getDeclaredField("counterPut");
		field.setAccessible(true);
		var puts = (AtomicLong)field.get(sm);
		var callback = Raft.class.getDeclaredField("onFollowerReceiveKeepAlive");
		callback.setAccessible(true);
		var ready = new CountDownLatch(1);
		var afterWrite = new CountDownLatch(2);
		// 保留真实回调，只在已应用对应批次后计数空 AppendEntries。
		Action0 originalCallback;
		raft.lock();
		try {
			originalCallback = requireNonNull((Action0)callback.get(raft));
			raft.setOnFollowerReceiveKeepAlive(() -> {
				originalCallback.run();
				long count = puts.get();
				if (count >= INITIAL_KEYS)
					ready.countDown();
				if (count > INITIAL_KEYS)
					afterWrite.countDown();
			});
		} finally {
			raft.unlock();
		}
		try {
			assertTrue(ready.await(20, TimeUnit.SECONDS), "未收到初始化写入后的心跳");
			sm.load();
			try (var tx = requireNonNull(env.database).beginTransaction()) {
				env.tables.getFirst().replace(tx, key(INITIAL_KEYS), env.value);
				tx.commit();
			}
			assertTrue(afterWrite.await(20, TimeUnit.SECONDS), "未收到新写入后的两次心跳");
			assertFalse(raft.isLeaderReady());
			assertTrue(sm.load() > 0);
			assertEquals(0.0, sm.load());
		} finally {
			raft.lock();
			try {
				raft.setOnFollowerReceiveKeepAlive(originalCallback);
			} finally {
				raft.unlock();
			}
		}
	}

	@Test
	void balanceOnlyMovesToAnAdditionalManagerWithCapacity() throws Exception {
		var sender = requireNonNull(leader.getManager()).getMasterAgent();
		for (var manager : env.managers) {
			if (manager != leader.getManager())
				manager.getMasterAgent().reportLoad(12_000);
		}
		for (int i = 0; i < 2; i++) {
			pollLoad();
			assertNull(sender.beginBalanceMove(original, 3000));
			assertNotNull(topology().findByBucketId(original.getBucketId()));
		}
		var source = original.getHost2Raft().entrySet().stream()
				.filter(e -> e.getValue().equals(leader.getRaft().getName())).findFirst().orElseThrow().getKey();
		int port = addFourthManager();
		var fourth = env.managers.getLast().getMasterAgent();
		assertNull(sender.beginBalanceMove(original, 3000));
		fourth.reportLoad(9500);
		pollLoad();
		assertNotNull(topology().findByBucketId(original.getBucketId()));
		assertTrue(buckets(env.managers.getLast()).isEmpty());
		// 同一身份重注册后即便已 ready，也不能把默认的 0 当成新样本。
		fourth.register("127.0.0.1", port, 0);
		fourth.setDbh2Ready();
		assertEquals(4, requireNonNull(env.master).getMaster().shadowReadyManager().length);
		assertNull(sender.beginBalanceMove(original, 3000));
		fourth.reportLoad(9500);
		assertNull(sender.beginBalanceMove(original, 3000));
		fourth.reportLoad(0);
		pollLoad();
		var target = topology().getBuckets().firstEntry().getValue();
		assertNotEquals(original.getBucketId(), target.getBucketId());
		var expected = new HashSet<>(original.getHost2Raft().keySet());
		assertTrue(expected.remove(source));
		assertTrue(expected.add("127.0.0.1_" + port));
		assertEquals(expected, target.getHost2Raft().keySet());
		assertEquals(Bucket.State.DEAD, requireNonNull(leader.getStateMachine().getBucket()).getState());
		checkData();
	}

	@Test
	void repeatedPlanAndAbortRespectTargetReportWindow() throws Exception {
		var sender = requireNonNull(leader.getManager()).getMasterAgent();
		for (var manager : env.managers)
			manager.getMasterAgent().reportLoad(manager == leader.getManager() ? 10_500 : 12_000);
		addFourthManager();
		var target = env.managers.getLast().getMasterAgent();
		target.reportLoad(3_000);
		// 同一份报告可接收两次新增副本。重取已有计划不重复计费，取消也不提前释放。
		for (int i = 0; i < 2; i++) {
			var plan = requireNonNull(sender.beginBalanceMove(original, 3_000));
			var retry = requireNonNull(sender.beginBalanceMove(original, 3_000));
			assertEquals(plan.getMigrationId(), retry.getMigrationId());
			sender.abortMigration(original.getDatabaseName(), original.getTableName(), original.getBucketId(),
					original.getEpoch(), plan.getMigrationId());
		}
		assertNull(sender.beginBalanceMove(original, 3_000));
		target.reportLoad(3_000);
		var next = requireNonNull(sender.beginBalanceMove(original, 3_000));
		sender.abortMigration(original.getDatabaseName(), original.getTableName(), original.getBucketId(),
				original.getEpoch(), next.getMigrationId());
		assertNotNull(topology().findByBucketId(original.getBucketId()));
		checkData();
	}

	@Test
	void splitStillWorksOnThreeManagers() throws Exception {
		leader.tryStartMigration(false);
		waitForWorker();
		var after = topology();
		assertEquals(2, after.getBuckets().size());
		assertNotNull(after.findByBucketId(original.getBucketId()));
		for (var bucket : after.buckets())
			assertEquals(original.getHost2Raft().keySet(), bucket.getHost2Raft().keySet());
		checkData();
	}
}
