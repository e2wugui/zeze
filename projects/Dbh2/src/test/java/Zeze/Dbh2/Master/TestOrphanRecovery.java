package Zeze.Dbh2.Master;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Dbh2.Bucket;
import Zeze.Dbh2.Dbh2;
import Zeze.Dbh2.Dbh2Agent;
import Zeze.Dbh2.Dbh2Manager;
import Zeze.Dbh2.Dbh2TestEnv;
import Zeze.Net.Binary;
import Zeze.Raft.RaftConfig;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Database.AbstractKVTable;
import Zeze.Util.OutObject;
import Zeze.Util.RocksDatabase;
import Zeze.Util.StableHash;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.rocksdb.RocksDBException;

/** 真实三副本桶，手动触发与 Master 定时器相同的重试，不缩短生产超时。 */
@Timeout(120)
public class TestOrphanRecovery {
	private static final String DB = "dbh2TestDb";
	private static final String TABLE = "table0";
	private final Dbh2TestEnv env = new Dbh2TestEnv();
	private Master master;
	private MasterDatabase db;

	@BeforeEach
	void start() throws Exception {
		env.prepareNewEnvironment();
		// 测试 XML 默认未开启重连，重启 Master 后需要原 Manager 重新注册。
		for (var manager : env.managers)
			manager.getMasterAgent().getService().getConfig().forEachConnector(c -> c.setAutoReconnect(true));
		bind(requireNonNull(env.master));
	}

	@AfterEach
	void stop() throws Exception {
		env.stopAll();
	}

	private void bind(Main main) throws Exception {
		master = main.getMaster();
		db = database(DB);
	}

	@SuppressWarnings("unchecked")
	private MasterDatabase database(String name) throws Exception {
		var field = Master.class.getDeclaredField("databases");
		field.setAccessible(true);
		return requireNonNull(((Map<String, MasterDatabase>)field.get(master)).get(name));
	}

	private void restartMaster() throws Exception {
		var home = master.getHome();
		requireNonNull(env.master).stop();
		env.master = new Main(home, "zeze.xml");
		env.master.start();
		bind(env.master);
	}

	private static void await(BooleanSupplier condition) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(35);
		while (!condition.getAsBoolean()) {
			assertTrue(System.nanoTime() < deadline, "condition timed out");
			Thread.sleep(50);
		}
	}

	private boolean persisted(long id) throws Exception {
		return persisted(db, id);
	}

	private static boolean persisted(MasterDatabase database, long id) throws Exception {
		return hasRecord(database, "rocksPendingDestroy", id);
	}

	private boolean retired(long id) throws Exception {
		return hasRecord(db, "rocksRetiredMoveSources", id);
	}

	private static boolean hasRecord(MasterDatabase database, String column, long id) throws Exception {
		var field = MasterDatabase.class.getDeclaredField(column);
		field.setAccessible(true);
		var key = new byte[8];
		ByteBuffer.longBeHandler.set(key, 0, id);
		return ((RocksDatabase.Table)field.get(database)).get(key) != null;
	}

	private Path directory(int index, BBucketMeta.Data target) {
		var root = env.managerHome(index).resolve(target.getDatabaseName()).resolve(target.getTableName());
		for (var name : target.getHost2Raft().values()) {
			var path = root.resolve(name.substring(name.lastIndexOf('_') + 1));
			if (Files.isRegularFile(path.resolve(name).resolve("raft.xml")))
				return path;
		}
		throw new AssertionError("missing replica " + index);
	}

	private void retryAndCheck(BBucketMeta.Data target, Path... dirs) throws Exception {
		await(() -> master.shadowReadyManager().length == 3);
		for (int i = 0; i < 10; i++)
			db.retryPendingDestroys();
		for (var dir : dirs)
			await(() -> !Files.exists(dir));
		for (int i = 0; i < 100 && persisted(target.getBucketId()); i++)
			Thread.sleep(50);
		assertFalse(persisted(target.getBucketId()));
		if (TABLE.equals(target.getTableName()))
			assertNotEquals(target.getBucketId(), requireNonNull(db.locateBucket(TABLE, Binary.Empty)).getBucketId());
	}

	// 在真实建表流程的同步批次前后注入异常，覆盖未提交、已提交但调用方收到异常两种结果。
	private static final class FailingPublication extends MasterDatabase implements AutoCloseable {
		boolean afterCommit;
		boolean closeAfterCommit;
		boolean stopped;
		BBucketMeta.Data attempted;

		FailingPublication(Master master) {
			super(master, "publicationTest");
		}

		@Override
		void saveTableAndDestroyIntents(String name, MasterTable.Data table, BBucketMeta.Data created,
										List<BBucketMeta.Data> aborted) throws RocksDBException {
			attempted = requireNonNull(created);
			if (afterCommit)
				super.saveTableAndDestroyIntents(name, table, created, aborted);
			if (closeAfterCommit)
				close();
			throw new RocksDBException("injected publication failure");
		}

		@Override
		public void close() {
			if (!stopped) {
				stopped = true;
				super.close();
			}
		}
	}

	@Test
	void publicationFailureCleansOnlyUnpublishedReplicas() throws Exception {
		try (var database = new FailingPublication(master)) {
			var isNew = new OutObject<Boolean>();
			assertThrows(RocksDBException.class, () -> database.createTable(TABLE, isNew));
			var old = requireNonNull(database.attempted);
			assertNull(database.getTable(TABLE));
			assertFalse(isNew.value);
			database.afterCommit = true;
			assertThrows(RocksDBException.class, () -> database.createTable(TABLE, isNew));
			var created = database.attempted;
			assertNotEquals(old.getBucketId(), created.getBucketId());
			assertFalse(persisted(database, created.getBucketId()));
			var existing = requireNonNull(database.createTable(TABLE, isNew));
			assertFalse(isNew.value);
			assertNotNull(existing.findByBucketId(created.getBucketId()));
			for (int i = 0; i < 100 && persisted(database, old.getBucketId()); i++)
				Thread.sleep(50);
			assertFalse(persisted(database, old.getBucketId()));
			for (int i = 0; i < 3; i++) {
				directory(i, created);
				var root = env.managerHome(i).resolve(old.getDatabaseName()).resolve(TABLE);
				for (var name : old.getHost2Raft().values())
					assertFalse(Files.exists(root.resolve(name.substring(name.lastIndexOf('_') + 1))));
			}
		}
	}

	@Test
	void publishedFirstBucketSurvivesRestartBeforeMemoryPublication() throws Exception {
		var isNew = new OutObject<Boolean>();
		BBucketMeta.Data bucket;
		try (var interrupted = new FailingPublication(master)) {
			interrupted.afterCommit = true;
			interrupted.closeAfterCommit = true;
			var error = assertThrows(RocksDBException.class, () -> interrupted.createTable(TABLE, isNew));
			assertEquals(1, error.getSuppressed().length);
			bucket = requireNonNull(interrupted.attempted);
			assertNull(interrupted.getTable(TABLE));
			assertThrows(IllegalStateException.class, () -> interrupted.createTable(TABLE, isNew));
			assertEquals(bucket.getBucketId() + 1, master.nextBucketId(), "结果未知时不得分配新桶");
		}
		restartMaster();
		await(() -> master.shadowReadyManager().length == 3);
		var recovered = database(bucket.getDatabaseName());
		recovered.retryPendingDestroys();
		assertFalse(persisted(recovered, bucket.getBucketId()));
		assertNotNull(requireNonNull(recovered.createTable(TABLE, isNew)).findByBucketId(bucket.getBucketId()));
		assertFalse(isNew.value);
		for (int i = 0; i < 3; i++)
			directory(i, bucket);
	}

	private BBucketMeta.Data stageCreation(String table, int replicas) throws Exception {
		var managers = master.choiceManagers();
		var bucket = new BBucketMeta.Data();
		bucket.setDatabaseName(DB);
		bucket.setTableName(table);
		bucket.setBucketId(master.nextBucketId());
		bucket.setEpoch(1);
		var build = MasterDatabase.class.getDeclaredMethod("buildRaftConfig", BBucketMeta.Data.class, ArrayList.class);
		build.setAccessible(true);
		var names = build.invoke(db, bucket, managers);
		db.saveDestroyIntent(bucket);
		managers.subList(replicas, managers.size()).clear();
		var create = MasterDatabase.class.getDeclaredMethod("createBucketRafts", ArrayList.class,
				BBucketMeta.Data.class, ArrayList.class);
		create.setAccessible(true);
		create.invoke(null, managers, bucket, names);
		return bucket;
	}

	@Test
	void restartCleansIntentsWithNoOrPartialReplicas() throws Exception {
		var empty = stageCreation("empty", 0);
		var partial = stageCreation("partial", 2);
		var dirs = new ArrayList<Path>();
		for (int i = 0; i < 3; i++) {
			var root = env.managerHome(i).resolve(DB).resolve("partial");
			if (Files.isDirectory(root))
				dirs.add(directory(i, partial));
		}
		assertEquals(2, dirs.size());
		assertTrue(persisted(empty.getBucketId()));
		assertTrue(persisted(partial.getBucketId()));
		restartMaster();
		retryAndCheck(empty);
		retryAndCheck(partial, dirs.toArray(Path[]::new));
		assertNull(db.getTable("empty"));
		assertNull(db.getTable("partial"));
	}

	@Test
	void restartBeforeFirstPublicationCleansOnlyOldBucketOfSameName() throws Exception {
		var bucket = stageCreation("recreated", 3);
		var agent = new Dbh2Agent(bucket.getRaftConfig());
		try {
			agent.initBucket(bucket, 0L);
		} finally {
			agent.close();
		}
		var first = directory(0, bucket);
		var second = directory(1, bucket);
		var last = directory(2, bucket);
		env.managers.get(2).stop();
		restartMaster();
		await(() -> master.shadowReadyManager().length == 2);
		assertNull(db.getTable(bucket.getTableName()));
		db.retryPendingDestroys();
		await(() -> !Files.exists(first) && !Files.exists(second));
		assertTrue(Files.exists(last));
		assertTrue(persisted(bucket.getBucketId()));
		var replacement = new Dbh2Manager(env.managerHome(2).toString(), "zeze2.xml");
		env.managers.set(2, replacement);
		replacement.start();
		await(() -> master.shadowReadyManager().length == 3);
		var database = requireNonNull(env.database);
		var name = bucket.getTableName();
		var table = (AbstractKVTable)database.openTable(name, StableHash.hash32(name));
		try {
			table.waitReady();
			var current = requireNonNull(db.locateBucket(name, Binary.Empty));
			assertNotEquals(bucket.getBucketId(), current.getBucketId());
			assertFalse(persisted(current.getBucketId()));
			var key = ByteBuffer.Wrap(new byte[]{42});
			try (var tx = database.beginTransaction()) {
				table.replace(tx, key, env.value);
				tx.commit();
			}
			retryAndCheck(bucket, last);
			assertEquals(current.getBucketId(), requireNonNull(db.locateBucket(name, Binary.Empty)).getBucketId());
			assertEquals(env.value, table.find(key));
			for (int i = 0; i < 3; i++)
				directory(i, current);
		} finally {
			table.close();
		}
	}

	@SuppressWarnings("unchecked")
	private static Dbh2 replica(Dbh2Manager manager, String names) throws Exception {
		var field = Dbh2Manager.class.getDeclaredField("dbh2s");
		field.setAccessible(true);
		return requireNonNull(((Map<String, Dbh2>)field.get(manager)).get(names));
	}

	private BBucketMeta.Data populatedSource() throws Exception {
		try (var tx = requireNonNull(env.database).beginTransaction()) {
			env.tables.getFirst().replace(tx, ByteBuffer.Wrap(new byte[]{42}), env.value);
			tx.commit();
		}
		return requireNonNull(db.locateBucket(TABLE, Binary.Empty));
	}

	private static boolean hasPhysicalTable(RocksDatabase database, String name) throws RocksDBException {
		return RocksDatabase.getCfDescriptors(database.getHomePath()).stream()
				.anyMatch(cf -> name.equals(new String(cf.getName(), StandardCharsets.UTF_8)));
	}

	@Test
	void failedLocalDropCannotAcknowledgeMasterUntilManagerReopens() throws Exception {
		var source = populatedSource();
		var names = RaftConfig.loadFromString(source.getRaftConfig()).getSortedNames();
		var replicas = new ArrayList<Dbh2>();
		for (var manager : env.managers)
			replicas.add(replica(manager, names));
		var leader = replicas.stream().filter(b -> b.getRaft().isLeaderReady()).findFirst().orElseThrow();
		int index = replicas.indexOf(leader);
		var manager = requireNonNull(leader.getManager());
		var dir = directory(index, source);
		var otherDir = directory((index + 1) % 3, source);
		var raftName = leader.getRaft().getName();
		leader.tryStartMigration(true);
		await(() -> requireNonNull(leader.getStateMachine().getBucket()).getState() == Bucket.State.DEAD);
		var target = requireNonNull(db.locateBucket(TABLE, Binary.Empty));
		assertNotEquals(source.getBucketId(), target.getBucketId());

		// 模拟 RocksDatabase 已从缓存除名但最后一个列族物理删除失败。其余列族真实删除。
		var field = Dbh2Manager.class.getDeclaredField("database");
		field.setAccessible(true);
		var real = (RocksDatabase)field.get(manager);
		var view = new LinkedHashMap<>(real.getTableMap());
		var failed = raftName + ".rafts";
		view.put(failed, requireNonNull(view.remove(failed)));
		var failing = mock(RocksDatabase.class);
		when(failing.getTableMap()).thenReturn(view);
		doAnswer(call -> {
			String name = call.getArgument(0);
			view.remove(name);
			if (name.equals(failed))
				throw new RocksDBException("injected drop failure");
			real.dropTable(name);
			return null;
		}).when(failing).dropTable(anyString());
		var reclaim = Dbh2Manager.class.getDeclaredMethod("reclaimDeadBucket", String.class, Dbh2.class);
		reclaim.setAccessible(true);
		var destroying = MasterDatabase.class.getDeclaredField("destroying");
		destroying.setAccessible(true);
		var active = (java.util.Set<?>)destroying.get(db);
		field.set(manager, failing);
		try {
			assertEquals(false, reclaim.invoke(manager, names, leader));
			assertFalse(view.containsKey(failed));
			assertTrue(hasPhysicalTable(real, failed));
			assertFalse(real.getTableMap().containsKey(raftName + ".logs"));
			var create = Dbh2Manager.class.getDeclaredMethod("createBucket", String.class, String.class, String.class);
			create.setAccessible(true);
			var xml = source.getRaftConfig().replace("RaftName", raftName);
			var rejected = assertThrows(InvocationTargetException.class, () -> create.invoke(manager, DB, TABLE, xml));
			assertInstanceOf(IOException.class, rejected.getCause());
			for (int i = 0; i < 2; i++) {
				db.retryPendingDestroys(System.nanoTime() + TimeUnit.MINUTES.toNanos(31));
				await(() -> !active.contains(source.getBucketId()));
				assertTrue(retired(source.getBucketId()));
				assertTrue(Files.exists(dir));
				assertFalse(Files.exists(otherDir));
			}
		} finally {
			field.set(manager, real);
		}
		manager.stop();
		await(() -> master.shadowReadyManager().length == 2);
		var replacement = new Dbh2Manager(env.managerHome(index).toString(), "zeze" + index + ".xml");
		env.managers.set(index, replacement);
		replacement.start();
		await(() -> master.shadowReadyManager().length == 3);
		var reopened = (RocksDatabase)field.get(replacement);
		assertTrue(reopened.getTableMap().containsKey(failed));
		db.retryPendingDestroys(System.nanoTime() + TimeUnit.MINUTES.toNanos(31));
		await(() -> !active.contains(source.getBucketId()));
		assertFalse(retired(source.getBucketId()));
		assertFalse(hasPhysicalTable(reopened, failed));
		assertFalse(Files.exists(dir));
		directory(index, target);
		// 测试只推进了回收时钟，客户端仍缓存旧路由，按新拓扑直接读目标桶。
		assertEquals(env.value, requireNonNull(env.commitServer).openBucket(target.getRaftConfig())
				.get(DB, TABLE, new Binary(new byte[]{42}), target.getBucketId(), target.getEpoch()).value());
	}

	@Test
	void committedMoveKeepsNewReplicasAndDeadSourceAfterRestart() throws Exception {
		var source = populatedSource();
		var names = RaftConfig.loadFromString(source.getRaftConfig()).getSortedNames();
		var replicas = new ArrayList<Dbh2>();
		for (var manager : env.managers)
			replicas.add(replica(manager, names));
		var leader = replicas.stream().filter(b -> b.getRaft().isLeaderReady()).findFirst().orElseThrow();
		leader.tryStartMigration(true);
		await(() -> requireNonNull(leader.getStateMachine().getBucket()).getState() == Bucket.State.DEAD);
		var target = requireNonNull(db.locateBucket(TABLE, Binary.Empty));
		assertNotEquals(source.getBucketId(), target.getBucketId());
		assertTrue(retired(source.getBucketId()));
		restartMaster();
		await(() -> master.shadowReadyManager().length == 3);
		db.retryPendingDestroys();
		assertFalse(persisted(target.getBucketId()));
		assertFalse(persisted(source.getBucketId()));
		assertTrue(retired(source.getBucketId()));
		assertFalse(retired(target.getBucketId()));
		assertEquals(target.getBucketId(), requireNonNull(db.locateBucket(TABLE, Binary.Empty)).getBucketId());
		assertEquals(env.value, env.tables.getFirst().find(ByteBuffer.Wrap(new byte[]{42})));
		for (int i = 0; i < 3; i++) {
			directory(i, target);
			directory(i, source);
		}
	}

	@Test
	void offlinePreparedFollowerIsReclaimedWithoutOldQuorum() throws Exception {
		var source = requireNonNull(db.locateBucket(TABLE, Binary.Empty));
		var names = RaftConfig.loadFromString(source.getRaftConfig()).getSortedNames();
		var replicas = new ArrayList<Dbh2>();
		var dirs = new ArrayList<Path>();
		for (int i = 0; i < 3; i++) {
			replicas.add(replica(env.managers.get(i), names));
			dirs.add(directory(i, source));
		}
		var leader = replicas.stream().filter(b -> b.getRaft().isLeaderReady()).findFirst().orElseThrow();
		int offline = (replicas.indexOf(leader) + 1) % 3;
		var config = env.managerHome(3).resolveSibling("fourth.xml");
		try (var socket = new ServerSocket(0)) {
			Files.writeString(config, Files.readString(Path.of("zeze2.xml"))
					.replace("7785", Integer.toString(socket.getLocalPort())));
		}
		var fourth = new Dbh2Manager(env.managerHome(3).toString(), config.toString());
		env.managers.add(fourth);
		fourth.getMasterAgent().getService().getConfig().forEachConnector(c -> c.setAutoReconnect(true));
		fourth.start();
		await(() -> master.shadowReadyManager().length == 4);

		// 等旧 Follower 持久化 Prepare，再让剩余多数派完成 Commit 和 Move。
		var server = requireNonNull(env.commitServer);
		var rocks = requireNonNull(server.getRocks());
		var address = server.getAcceptorAddress();
		var batches = new BPrepareBatches.Data();
		var batch = new BPrepareBatch.Data("127.0.0.1_11000", DB, TABLE, source.getBucketId(), source.getEpoch(), null);
		var key = new Binary(new byte[]{42});
		batch.getBatch().getPuts().put(key, new Binary(env.value.Copy()));
		batches.getDatas().put(source.getRaftConfig(), batch);
		var decision = rocks.commitDecide(address.getKey(), address.getValue(), batches);
		await(() -> replicas.get(offline).getStateMachine().getTransactions().containsKey(decision.tid));
		env.managers.get(offline).stop();
		await(() -> master.shadowReadyManager().length == 3);
		rocks.commitDeliver(decision);
		leader.tryStartMigration(true);
		await(() -> requireNonNull(leader.getStateMachine().getBucket()).getState() == Bucket.State.DEAD);
		var target = requireNonNull(db.locateBucket(TABLE, key));
		assertNotEquals(source.getBucketId(), target.getBucketId());
		assertTrue(retired(source.getBucketId()));
		assertFalse(retired(target.getBucketId()));
		// 一份由 Manager 自主回收，另一份交给 Master，重复销毁必须幂等。
		var reclaim = Dbh2Manager.class.getDeclaredMethod("reclaimDeadBucket", String.class, Dbh2.class);
		reclaim.setAccessible(true);
		assertEquals(true, reclaim.invoke(leader.getManager(), names, leader));
		db.retryPendingDestroys(System.nanoTime() + TimeUnit.MINUTES.toNanos(31));
		for (int i = 0; i < 3; i++) {
			var dir = dirs.get(i);
			if (i != offline)
				await(() -> !Files.exists(dir));
		}
		assertTrue(Files.exists(dirs.get(offline)));
		assertTrue(retired(source.getBucketId()));

		restartMaster();
		await(() -> master.shadowReadyManager().length == 3);
		var replacement = new Dbh2Manager(env.managerHome(offline).toString(), "zeze" + offline + ".xml");
		env.managers.set(offline, replacement);
		replacement.start();
		await(() -> master.shadowReadyManager().length == 4);
		var stale = replica(replacement, names);
		assertFalse(stale.getRaft().isLeaderReady());
		assertTrue(stale.getStateMachine().getTransactions().containsKey(decision.tid));
		db.retryPendingDestroys(System.nanoTime() + TimeUnit.MINUTES.toNanos(29));
		assertTrue(retired(source.getBucketId()));
		assertTrue(Files.exists(dirs.get(offline)));
		db.retryPendingDestroys(System.nanoTime() + TimeUnit.MINUTES.toNanos(31));
		await(() -> !Files.exists(dirs.get(offline)));
		for (int i = 0; i < 100 && retired(source.getBucketId()); i++)
			Thread.sleep(50);
		assertFalse(retired(source.getBucketId()));
		assertEquals(target.getBucketId(), requireNonNull(db.locateBucket(TABLE, key)).getBucketId());
		assertEquals(env.value, server.openBucket(target.getRaftConfig())
				.get(DB, TABLE, key, target.getBucketId(), target.getEpoch()).value());
		for (int i = 0; i < 4; i++)
			if (i != offline)
				directory(i, target);
	}

	@Test
	void abortWhileOfflineSurvivesMasterRestart() throws Exception {
		offline(true);
	}

	@Test
	void staleWhileOfflineRetriesAfterReconnect() throws Exception {
		offline(false);
	}

	private void offline(boolean explicit) throws Exception {
		var agent = env.managers.getFirst().getMasterAgent();
		var source = agent.getBuckets(DB, TABLE).getBuckets().firstEntry().getValue();
		var plan = agent.beginMigration(DB, TABLE, source.getBucketId(), source.getEpoch(), true, Binary.Empty);
		var target = plan.getTargetBucket();
		assertFalse(persisted(target.getBucketId()), "active target must not be queued");
		var first = directory(0, target);
		var second = directory(1, target);
		var last = directory(2, target);
		env.managers.get(2).stop();
		await(() -> master.shadowReadyManager().length == 2);
		if (explicit) {
			agent.abortMigration(DB, TABLE, source.getBucketId(), source.getEpoch(), plan.getMigrationId());
		} else {
			var table = requireNonNull(db.getTable(TABLE));
			table.lock();
			try {
				requireNonNull(table.activeMigrations.get(source.getBucketId())).lastProgressNanos =
						System.nanoTime() - TimeUnit.MINUTES.toNanos(11);
			} finally {
				table.unlock();
			}
			assertEquals(1, db.abortStaleMigrations());
		}
		await(() -> !Files.exists(first) && !Files.exists(second));
		assertTrue(Files.exists(last));
		assertTrue(persisted(target.getBucketId()));
		assertFalse(retired(source.getBucketId()));
		if (explicit)
			restartMaster();
		assertTrue(requireNonNull(db.getTable(TABLE)).activeMigrations.isEmpty());
		assertTrue(persisted(target.getBucketId()));
		var replacement = new Dbh2Manager(env.managerHome(2).toString(), "zeze2.xml");
		env.managers.set(2, replacement);
		replacement.start();
		retryAndCheck(target, first, second, last);
		assertEquals(source.getBucketId(), requireNonNull(db.locateBucket(TABLE, Binary.Empty)).getBucketId());
	}

	@Test
	void restartBetweenCreateAndPlanCleansReplicasAndRejectsLateCreate() throws Exception {
		var target = stageCreation(TABLE, 3);
		var first = directory(0, target);
		var second = directory(1, target);
		var last = directory(2, target);
		String xml;
		try (var paths = Files.walk(first)) {
			xml = Files.readString(paths.filter(p -> p.endsWith("raft.xml")).findFirst().orElseThrow());
		}
		assertTrue(persisted(target.getBucketId()));
		db.retryPendingDestroys();
		restartMaster();
		retryAndCheck(target, first, second, last);
		var late = Dbh2Manager.class.getDeclaredMethod("createBucket", String.class, String.class, String.class);
		late.setAccessible(true);
		var error = assertThrows(InvocationTargetException.class,
				() -> late.invoke(env.managers.getFirst(), DB, TABLE, xml));
		assertInstanceOf(IOException.class, error.getCause());
		assertFalse(Files.exists(first));
	}
}
