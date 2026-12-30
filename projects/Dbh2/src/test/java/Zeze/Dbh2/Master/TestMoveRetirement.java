package Zeze.Dbh2.Master;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import harness.Fast;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Builtin.Dbh2.Master.BRegister;
import Zeze.Builtin.Dbh2.Master.CommitMigration;
import Zeze.Builtin.Dbh2.Master.DestroyBucket;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.RpcTimeoutException;
import Zeze.Net.Service;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.rocksdb.RocksDBException;

@Fast
public class TestMoveRetirement {
	private Master master;
	private MasterDatabase db;
	private boolean failWrite;

	@BeforeEach
	void setup(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		master = new Master(home.toString(), new Config());
		db = new MasterDatabase(master, "db") {
			@Override
			void saveTableAndCommittedMigrationRocks(String name, MasterTable.Data table,
												 BMigrationPlan.Data plan, BBucketMeta.@Nullable Data retired)
					throws RocksDBException {
				if (failWrite)
					throw new RocksDBException("injected failure before publication");
				super.saveTableAndCommittedMigrationRocks(name, table, plan, retired);
			}
		};
		var table = new MasterTable.Data();
		table.created = true;
		table.getBuckets().put(Binary.Empty, bucket(1));
		db.getTables().put("t", table);
	}

	@AfterEach
	void close() {
		db.close();
		master.close();
	}

	private static BBucketMeta.Data bucket(long id) {
		var meta = new BBucketMeta.Data();
		meta.setDatabaseName("db");
		meta.setTableName("t");
		meta.setBucketId(id);
		meta.setEpoch(id);
		meta.setRaftConfig("raft-" + id);
		meta.getHost2Raft().put("manager", "node_" + id);
		return meta;
	}

	private CommitMigration begin(long id, boolean move) {
		var plan = new BMigrationPlan.Data();
		plan.setMigrationId(100 + id);
		plan.setSourceBucketId(id);
		plan.setSourceEpoch(id);
		plan.setNewSourceEpoch(id + 1);
		plan.setIsMove(move);
		var target = bucket(id + 1);
		if (!move) {
			plan.setSplitKey(new Binary(new byte[]{5}));
			target.setKeyFirst(plan.getSplitKey());
		}
		plan.setTargetBucket(target);
		requireNonNull(db.getTable("t")).activeMigrations.put(id,
				new MasterTable.ActiveMigration(plan, System.currentTimeMillis()));
		var rpc = new CommitMigration();
		rpc.Argument.setDatabaseName("db");
		rpc.Argument.setTableName("t");
		rpc.Argument.setSourceBucketId(id);
		rpc.Argument.setSourceEpoch(id);
		rpc.Argument.setMigrationId(plan.getMigrationId());
		return rpc;
	}

	private void commit(CommitMigration rpc) throws Exception {
		assertEquals(0, db.commitMigration(rpc));
		assertEquals(Master.eMigrationCommitted, rpc.Result.getStatus());
	}

	@SuppressWarnings("unchecked")
	private Map<Long, MasterDatabase.DestroyTask> tasks() throws Exception {
		var field = MasterDatabase.class.getDeclaredField("pendingDestroy");
		field.setAccessible(true);
		return (Map<Long, MasterDatabase.DestroyTask>)field.get(db);
	}

	private void reopen() {
		db.close();
		db = new MasterDatabase(master, "db");
	}

	@SuppressWarnings("unchecked")
	private Master.Manager manager(Service service, int port) throws Exception {
		var data = new BRegister.Data();
		data.setDbh2RaftAcceptorName("host");
		data.setPort(port);
		var socket = mock(AsyncSocket.class, withSettings().useConstructor(service));
		when(socket.getService()).thenReturn(service);
		when(socket.Send(any(DestroyBucket.class))).thenAnswer(call -> reply(call.getArgument(0), 0));
		var manager = new Master.Manager(socket, data);
		manager.ready = true;
		var field = Master.class.getDeclaredField("managers");
		field.setAccessible(true);
		((List<Master.Manager>)field.get(master)).add(manager);
		return manager;
	}

	private static boolean reply(DestroyBucket rpc, long code) throws Exception {
		requireNonNull(rpc.getService()).removeRpcContext(rpc.getSessionId(), rpc);
		rpc.setResultCode(code);
		rpc.setFutureResultOrCallHandle();
		return true;
	}

	private void retire(Master.Manager... replicas) throws Exception {
		var hosts = requireNonNull(db.locateBucket("t", Binary.Empty)).getHost2Raft();
		hosts.clear();
		for (var replica : replicas)
			hosts.put(replica.identity(), "node_" + replica.data.getPort());
		commit(begin(1, true));
	}

	private void retry() throws Exception {
		var field = MasterDatabase.class.getDeclaredField("destroying");
		field.setAccessible(true);
		var active = (Set<?>)field.get(db);
		db.retryPendingDestroys(System.nanoTime() + TimeUnit.MINUTES.toNanos(31));
		long start = System.nanoTime();
		while (active.contains(1L)) {
			assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10));
			Thread.sleep(5);
		}
	}

	@Test
	void onlySuccessfulReplicasAreSkippedAcrossRetries() throws Exception {
		var service = new Service("retirement");
		try {
			var a = manager(service, 1);
			var b = manager(service, 2);
			var c = manager(service, 3);
			doReturn(false).doAnswer(call -> {
				DestroyBucket rpc = call.getArgument(0);
				service.removeRpcContext(rpc.getSessionId(), rpc);
				requireNonNull(rpc.getFuture()).setException(RpcTimeoutException.getInstance());
				return true;
			}).doAnswer(call -> reply(call.getArgument(0), 1))
					.doAnswer(call -> reply(call.getArgument(0), 0)).when(b.socket).Send(any(DestroyBucket.class));
			c.ready = false;
			retire(a, b, c);
			retry();
			// 同一身份换连接不丢确认。B 依次发送失败、超时、返回非零，第四轮才成功。
			a.ready = false;
			var replacement = manager(service, 1);
			retry();
			retry();
			retry();
			retry();
			assertEquals(Set.of(a.identity(), b.identity()), requireNonNull(tasks().get(1L)).confirmedManagers());
			verify(a.socket).Send(any(DestroyBucket.class));
			verify(replacement.socket, never()).Send(any(DestroyBucket.class));
			verify(b.socket, times(4)).Send(any(DestroyBucket.class));
			verify(c.socket, never()).Send(any(DestroyBucket.class));
			reopen();
			assertTrue(requireNonNull(tasks().get(1L)).confirmedManagers().isEmpty());
			c.ready = true;
			retry();
			assertTrue(tasks().isEmpty());
			verify(replacement.socket).Send(any(DestroyBucket.class));
			verify(b.socket, times(5)).Send(any(DestroyBucket.class));
			verify(c.socket).Send(any(DestroyBucket.class));
			reopen();
			assertTrue(tasks().isEmpty());
		} finally {
			service.stop();
		}
	}

	@Test
	void failedRecordDeletionRetriesWithoutResending(@TempDir Path temp) throws Exception {
		var service = new Service("retirement-delete");
		try {
			var a = manager(service, 1);
			retire(a);
			// 用已关闭的独立库模拟删除失败，实际退役记录仍保留在原库中。
			var field = MasterDatabase.class.getDeclaredField("rocksRetiredMoveSources");
			field.setAccessible(true);
			var real = field.get(db);
			try {
				try (var closed = new RocksDatabase(temp.resolve("closed").toString())) {
					field.set(db, closed.getOrAddTable("retired"));
				}
				retry();
				assertEquals(Set.of(a.identity()), requireNonNull(tasks().get(1L)).confirmedManagers());
			} finally {
				field.set(db, real);
			}
			retry();
			assertTrue(tasks().isEmpty());
			verify(a.socket).Send(any(DestroyBucket.class));
			reopen();
			assertTrue(tasks().isEmpty());
		} finally {
			service.stop();
		}
	}

	@Test
	void emptyReplicaListCannotCompleteRetirement() throws Exception {
		retire();
		retry();
		reopen();
		assertTrue(tasks().containsKey(1L));
	}

	@Test
	void onlyRetiredSourcesWaitForTheFullGracePeriod() {
		long start = System.nanoTime();
		long grace = TimeUnit.MINUTES.toNanos(30);
		var retired = new MasterDatabase.DestroyTask(bucket(1), true, start);
		assertFalse(retired.isDue(start + grace - 1, 140_000));
		assertTrue(retired.isDue(start + grace, 140_000));
		assertFalse(retired.isDue(start + grace, 3_600_000));
		assertTrue(retired.isDue(start + 2 * grace, 3_600_000));
		assertTrue(new MasterDatabase.DestroyTask(bucket(2), false, start).isDue(start, 3_600_000));
	}

	@Test
	void consecutiveMovesKeepOriginalIdentitiesAndReplayDoesNotRestartGrace() throws Exception {
		var first = begin(1, true);
		commit(first);
		var original = requireNonNull(tasks().get(1L));
		commit(begin(2, true));
		var replay = new CommitMigration();
		replay.Argument = first.Argument;
		commit(replay);
		assertSame(original, tasks().get(1L));
		long beforeRestart = System.nanoTime();
		reopen();
		assertEquals(Set.of(1L, 2L), tasks().keySet());
		for (var entry : tasks().entrySet()) {
			var task = entry.getValue();
			assertTrue(task.retired());
			assertTrue(task.queuedNanos() - beforeRestart >= 0);
			assertEquals("raft-" + entry.getKey(), task.bucket().getRaftConfig());
			assertEquals("node_" + entry.getKey(), task.bucket().getHost2Raft().get("manager"));
		}
		assertEquals(3, requireNonNull(db.locateBucket("t", Binary.Empty)).getBucketId());
	}

	@Test
	void splitPreservesSourceWithoutRetiringIt() throws Exception {
		commit(begin(1, false));
		assertTrue(tasks().isEmpty());
		reopen();
		assertTrue(tasks().isEmpty());
		assertEquals(2, requireNonNull(db.getTable("t")).getBuckets().size());
		assertEquals(1, requireNonNull(db.locateBucket("t", Binary.Empty)).getBucketId());
	}

	@Test
	void failedPublicationKeepsSourceAndDoesNotScheduleDestruction() throws Exception {
		var rpc = begin(1, true);
		failWrite = true;
		assertThrows(RocksDBException.class, () -> db.commitMigration(rpc));
		assertTrue(tasks().isEmpty());
		assertEquals(1, requireNonNull(db.locateBucket("t", Binary.Empty)).getBucketId());
		assertTrue(requireNonNull(db.getTable("t")).activeMigrations.containsKey(1L));
		failWrite = false;
		commit(rpc);
		assertEquals(Set.of(1L), tasks().keySet());
	}
}
