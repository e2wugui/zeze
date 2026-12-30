package Zeze.Dbh2.Master;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import harness.Fast;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Builtin.Dbh2.Master.BRegister;
import Zeze.Builtin.Dbh2.Master.BeginMigration;
import Zeze.Builtin.Dbh2.Master.ReportLoad;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Util.Task;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Fast
public class TestBalanceMovePlacement {
	private Master master;
	private MasterDatabase db;
	private final MasterTable.Data table = new MasterTable.Data();
	private final BBucketMeta.Data source = new BBucketMeta.Data();
	private Master.Manager sender;
	private List<Master.Manager> managers;

	private Master.Manager add(double load, boolean replica) {
		var data = new BRegister.Data();
		data.setDbh2RaftAcceptorName("127.0.0.1");
		data.setPort(7000 + managers.size());
		var m = new Master.Manager(mock(AsyncSocket.class), data);
		m.load = load;
		m.loadReported = true;
		m.ready = true;
		managers.add(m);
		if (replica)
			source.getHost2Raft().put(m.identity(), "raft" + data.getPort());
		return m;
	}

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setup(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		master = new Master(home.toString(), new Config());
		db = new MasterDatabase(master, "db");
		var field = Master.class.getDeclaredField("managers");
		field.setAccessible(true);
		managers = (List<Master.Manager>)field.get(master);
		source.setBucketId(42);
		source.setEpoch(1);
		table.getBuckets().put(Binary.Empty, source);
		db.getTables().put("t", table);
		sender = add(10_500, true);
		add(12_000, true);
		add(13_000, true);
	}

	@AfterEach
	void close() {
		if (db != null)
			db.close();
		if (master != null)
			master.close();
	}

	private BeginMigration request() {
		var rpc = new BeginMigration();
		rpc.setSender(sender.socket);
		rpc.Argument.setDatabaseName("db");
		rpc.Argument.setTableName("t");
		rpc.Argument.setSourceBucketId(42);
		rpc.Argument.setSourceEpoch(1);
		rpc.Argument.setIsMove(true);
		rpc.Argument.setBalanceMoveLoad(3_000);
		return rpc;
	}

	private List<Master.Manager> choose() {
		return master.choiceBalanceMoveManagers(sender.socket, source.getHost2Raft().keySet(), 3_000);
	}

	@Test
	void unreportedLoadOnlyBlocksAutomaticPlacement() throws Exception {
		var newcomer = add(0, false);
		newcomer.loadReported = false;
		assertFalse(choose().contains(newcomer));
		assertEquals(master.errorCode(Master.eNoBalanceBenefit), db.beginMigration(request()));
		assertTrue(table.activeMigrations.isEmpty());
		assertEquals(1, master.nextBucketId());
		assertEquals(1, master.nextMigrationId());

		report(newcomer, 0);
		assertTrue(choose().contains(newcomer));
		var retained = managers.get(1);
		retained.loadReported = false;
		assertFalse(choose().contains(retained));
		sender.loadReported = false;
		assertTrue(choose().isEmpty());
		for (var manager : managers)
			manager.loadReported = false;
		assertEquals(3, master.choiceManagers().size());
		assertEquals(3, master.choiceSmallLoadManagers().size());
	}

	private void report(Master.Manager manager, double load) throws Exception {
		var rpc = new ReportLoad();
		rpc.setSender(manager.socket);
		rpc.Argument.setLoad(load);
		assertEquals(0, master.ProcessReportLoadRequest(rpc));
	}

	@Test
	void invalidReportRevokesEligibilityUntilNextValidSample() throws Exception {
		var newcomer = add(0, false);
		for (double invalid : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
			report(newcomer, invalid);
			assertFalse(newcomer.loadReported);
			assertFalse(choose().contains(newcomer));
			report(newcomer, 0);
			assertTrue(choose().contains(newcomer));
		}
	}

	@Test
	void incompleteReportKeepsMeasuredAndIncomingLoadUntilValidReport() throws Exception {
		var target = add(7_000, false);
		assertTrue(choose().contains(target));
		var incoming = Master.Manager.class.getDeclaredField("estimatedIncomingLoad");
		incoming.setAccessible(true);
		assertEquals(3_000, incoming.getDouble(target));
		report(target, -1);
		assertFalse(target.loadReported);
		assertEquals(7_000, target.load);
		assertEquals(3_000, incoming.getDouble(target));
		assertFalse(choose().contains(target));
		assertTrue(master.choiceSmallLoadManagers().contains(target));
		report(target, 0);
		assertEquals(0, incoming.getDouble(target));
		assertTrue(choose().contains(target));
	}

	@Test
	void repeatedSkipsDoNotAllocateOrReserve() throws Exception {
		for (int i = 0; i < 3; i++) {
			assertEquals(master.errorCode(Master.eNoBalanceBenefit), db.beginMigration(request()));
			assertTrue(table.activeMigrations.isEmpty());
			assertSame(source, table.findByBucketId(42));
		}
		assertEquals(1, master.nextBucketId());
		assertEquals(1, master.nextMigrationId());
		assertEquals(3, master.choiceSmallLoadManagers().size());
	}

	@Test
	void existingReplicasAreNotChargedTwiceAndSenderIsExcluded() {
		var newcomer = add(2_000, false);
		// 两个保留副本的实测负载均高于发起者，加上桶负载甚至会触及上限。
		assertEquals(List.of(newcomer, managers.get(1), managers.get(2)), choose());
		var lighter = add(1_000, false);
		assertEquals(List.of(lighter, newcomer, managers.get(1)), choose());
	}

	@Test
	void newReplicaMustStrictlyImproveLoadAndStayBelowLimit() throws Exception {
		var newcomer = add(9_500, false);
		assertFalse(choose().contains(newcomer));
		report(newcomer, 7_500);
		assertFalse(choose().contains(newcomer));
		report(newcomer, 7_499);
		assertTrue(choose().contains(newcomer));
		report(sender, 18_000);
		report(newcomer, 13_000);
		assertFalse(choose().contains(newcomer));
		report(newcomer, 12_999);
		assertTrue(choose().contains(newcomer));
	}

	@Test
	void concurrentSourcesShareIncomingLoadUntilTargetReports() throws Exception {
		var sources = List.copyOf(managers);
		for (int i = 0; i < sources.size(); i++)
			report(sources.get(i), 14_000 + i * 500);
		var target = add(6_500, false);
		var replicas = source.getHost2Raft().keySet();
		var start = new CyclicBarrier(3);
		try (var pool = Executors.newFixedThreadPool(3)) {
			var results = sources.stream().map(m -> pool.submit(() -> {
				start.await(10, TimeUnit.SECONDS);
				return master.choiceBalanceMoveManagers(m.socket, replicas, 3_500);
			})).toList();
			int accepted = 0;
			for (var result : results) {
				var selected = result.get(10, TimeUnit.SECONDS);
				if (selected.size() == 3) {
					assertTrue(selected.contains(target));
					accepted++;
				}
			}
			assertEquals(2, accepted);
		}
		assertEquals(6_500, target.load);
		report(sender, 14_000);
		assertFalse(choose().contains(target));
		report(target, 6_500);
		assertTrue(choose().contains(target));
	}

	@Test
	void onlyAutomaticMovesSortByEstimatedLoad() throws Exception {
		report(managers.get(1), 500);
		report(managers.get(2), 1000);
		var first = add(2_000, false);
		var second = add(4_000, false);
		assertSame(first, choose().getLast());
		assertSame(first, master.choiceSmallLoadManagers().getLast());
		assertEquals(List.of(managers.get(1), managers.get(2), second), choose());
	}

	@Test
	void incompletePlacementDoesNotChargeNewReplica() throws Exception {
		var target = add(7_000, false);
		var retained = managers.get(1);
		retained.ready = false;
		assertEquals(master.errorCode(Master.eNoBalanceBenefit), db.beginMigration(request()));
		retained.ready = true;
		assertTrue(choose().contains(target));
		assertFalse(choose().contains(target));
	}

	@Test
	void skipUnreadyUnregisteredAndNonReplicaSenders() throws Exception {
		var newcomer = add(0, false);
		newcomer.ready = false;
		assertFalse(choose().contains(newcomer));
		newcomer.ready = true;
		for (var socket : List.of(newcomer.socket, mock(AsyncSocket.class))) {
			var rpc = request();
			rpc.setSender(socket);
			assertEquals(master.errorCode(Master.eNoBalanceBenefit), db.beginMigration(rpc));
		}
		sender.ready = false;
		assertTrue(choose().isEmpty());
	}

	@Test
	void existingPlanWinsEvenWhenPlacementIsNoLongerAvailable() throws Exception {
		var plan = new BMigrationPlan.Data();
		plan.setSourceBucketId(42);
		plan.setSourceEpoch(1);
		plan.setMigrationId(55);
		table.activeMigrations.put(42L, new MasterTable.ActiveMigration(plan, System.currentTimeMillis()));
		var rpc = request();
		assertEquals(0, db.beginMigration(rpc));
		assertEquals(55, rpc.Result.getMigrationId());
	}
}
