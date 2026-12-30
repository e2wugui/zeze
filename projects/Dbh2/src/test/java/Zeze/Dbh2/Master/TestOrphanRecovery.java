package Zeze.Dbh2.Master;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Dbh2.Bucket;
import Zeze.Dbh2.Dbh2;
import Zeze.Dbh2.Dbh2Manager;
import Zeze.Dbh2.Dbh2TestEnv;
import Zeze.Net.Binary;
import Zeze.Raft.RaftConfig;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.RocksDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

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

	@SuppressWarnings("unchecked")
	private void bind(Main main) throws Exception {
		master = main.getMaster();
		var field = Master.class.getDeclaredField("databases");
		field.setAccessible(true);
		db = requireNonNull(((Map<String, MasterDatabase>)field.get(master)).get(DB));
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
		var field = MasterDatabase.class.getDeclaredField("rocksPendingDestroy");
		field.setAccessible(true);
		var key = new byte[8];
		ByteBuffer.longBeHandler.set(key, 0, id);
		return ((RocksDatabase.Table)field.get(db)).get(key) != null;
	}

	private Path directory(int index, BBucketMeta.Data target) {
		var root = env.managerHome(index).resolve(DB).resolve(TABLE);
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
		assertNotEquals(target.getBucketId(), requireNonNull(db.locateBucket(TABLE, Binary.Empty)).getBucketId());
	}

	@Test
	@SuppressWarnings("unchecked")
	void committedMoveKeepsNewReplicasAndDeadSourceAfterRestart() throws Exception {
		try (var tx = requireNonNull(env.database).beginTransaction()) {
			env.tables.getFirst().replace(tx, ByteBuffer.Wrap(new byte[]{42}), env.value);
			tx.commit();
		}
		var source = requireNonNull(db.locateBucket(TABLE, Binary.Empty));
		var names = RaftConfig.loadFromString(source.getRaftConfig()).getSortedNames();
		var field = Dbh2Manager.class.getDeclaredField("dbh2s");
		field.setAccessible(true);
		var replicas = new ArrayList<Dbh2>();
		for (var manager : env.managers)
			replicas.add(requireNonNull(((Map<String, Dbh2>)field.get(manager)).get(names)));
		var leader = replicas.stream().filter(b -> b.getRaft().isLeaderReady()).findFirst().orElseThrow();
		leader.tryStartMigration(true);
		await(() -> requireNonNull(leader.getStateMachine().getBucket()).getState() == Bucket.State.DEAD);
		var target = requireNonNull(db.locateBucket(TABLE, Binary.Empty));
		assertNotEquals(source.getBucketId(), target.getBucketId());
		restartMaster();
		await(() -> master.shadowReadyManager().length == 3);
		db.retryPendingDestroys();
		assertFalse(persisted(target.getBucketId()));
		assertFalse(persisted(source.getBucketId()));
		assertEquals(target.getBucketId(), requireNonNull(db.locateBucket(TABLE, Binary.Empty)).getBucketId());
		assertEquals(env.value, env.tables.getFirst().find(ByteBuffer.Wrap(new byte[]{42})));
		for (int i = 0; i < 3; i++) {
			directory(i, target);
			directory(i, source);
		}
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
		var managers = master.choiceSmallLoadManagers();
		var target = new BBucketMeta.Data();
		target.setDatabaseName(DB);
		target.setTableName(TABLE);
		target.setBucketId(master.nextBucketId());
		var build = MasterDatabase.class.getDeclaredMethod("buildRaftConfig", BBucketMeta.Data.class, ArrayList.class);
		build.setAccessible(true);
		var names = build.invoke(db, target, managers);
		db.saveDestroyIntent(target);
		var create = MasterDatabase.class.getDeclaredMethod("createBucketRafts", ArrayList.class,
				BBucketMeta.Data.class, ArrayList.class);
		create.setAccessible(true);
		create.invoke(null, managers, target, names);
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
