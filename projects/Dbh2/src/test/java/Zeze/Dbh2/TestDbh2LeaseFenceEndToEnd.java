package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import java.nio.file.Files;
import java.nio.file.Path;
import Zeze.Config;
import Zeze.Net.Acceptor;
import Zeze.Net.ServiceConf;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.GcmLeaseCoordinator;
import Zeze.Transaction.LeaseFence;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Dbh2 端到端范式 D 租约栅栏集成测试（完整 Master + 3 Manager + Raft Bucket + Commit/CommitServer）：
 * <ol>
 *     <li>同 2PC 事务内业务表写入 + {@code checkAndAdvanceFence}：活跃放行、倒退 seq/吊销后原子回滚业务写入；</li>
 *     <li>先吊销后激活墓碑保护与 {@code gcRevokedFences} 清理；</li>
 *     <li>{@link GcmLeaseCoordinator} 通过 {@code ServiceLoader<DatabaseProvider>} 自动接入 Dbh2 控制面与 D-Direct 吊销；</li>
 *     <li>远程 CommitServer 模式（{@code LocalCommit=false}）正确透传 {@link LeaseFence.FenceRejectedException}。</li>
 * </ol>
 */
@Timeout(180)
public class TestDbh2LeaseFenceEndToEnd {
	private static ByteBuffer bytes(int v) {
		var bb = ByteBuffer.Allocate(4);
		bb.WriteInt4(v);
		return bb;
	}

	@Test
	void testDbh2DatabaseFenceContractAndTransactionalRollback() throws Exception {
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		try {
			var db = requireNonNull(env.database);
			var bizTable = env.tables.getFirst();
			// R8 F4: LocalCommit=true（测试环境进程内协调器）必须在多服门禁返回 supportsLeaseFence()==false
			Assertions.assertFalse(db.supportsLeaseFence(),
					"Dbh2 LocalCommit=true must fail-closed on supportsLeaseFence()");
			db.ensureLeaseFenceTable();

			var dep = "dbh2-dep-e2e";
			// 1. 激活槽位 0，同 2PC 事务写业务键 k=1 + 推进 seq=1 成功
			db.activateFenceSlot(dep, 100L, 0);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, 100L, 0, 1L);
				bizTable.replace(tx, bytes(1), bytes(111));
				tx.commit();
			}
			Assertions.assertEquals(bytes(111), bizTable.find(bytes(1)));

			// 2. 相同或倒退 seq=1 必须抛出 FenceRejectedException 且业务键 k=1 不得被覆盖
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, 100L, 0, 1L);
				bizTable.replace(tx, bytes(1), bytes(999));
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, tx::commit);
			}
			Assertions.assertEquals(bytes(111), bizTable.find(bytes(1)));

			// 3. D-Direct 吊销 epoch=100 后，推进 seq=2 必须抛 FenceRejectedException 且原子回滚业务写入
			db.revokeFenceEpoch(dep, 100L, 4);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, 100L, 0, 2L);
				bizTable.replace(tx, bytes(1), bytes(888));
				bizTable.replace(tx, bytes(2), bytes(222));
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, tx::commit);
			}
			Assertions.assertEquals(bytes(111), bizTable.find(bytes(1)));
			Assertions.assertNull(bizTable.find(bytes(2)));

			// 4. 先吊销后激活墓碑保护：槽位 3 从未激活过，吊销后再 activate 不得复活
			db.activateFenceSlot(dep, 100L, 3);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, 100L, 3, 1L);
				bizTable.replace(tx, bytes(3), bytes(333));
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, tx::commit);
			}
			Assertions.assertNull(bizTable.find(bytes(3)));

			// 5. gcRevokedFences 清理小于 minActiveEpoch 的全部旧槽位（含已吊销 epoch=100 与正常关闭未吊销的 ACTIVE epoch=150，不误删活跃 epoch=200）
			db.activateFenceSlot(dep, 150L, 0);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, 150L, 0, 1L);
				tx.commit();
			}
			db.activateFenceSlot(dep, 200L, 0);
			db.gcRevokedFences(dep, 200L);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, 200L, 0, 1L);
				bizTable.replace(tx, bytes(4), bytes(444));
				tx.commit();
			}
			Assertions.assertEquals(bytes(444), bizTable.find(bytes(4)));
			// R8 F5: 干净关闭未吊销的 epoch=150 在 GC 后也必须被物理删除且后续提交被拒
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, 150L, 0, 2L);
				bizTable.replace(tx, bytes(6), bytes(666));
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, tx::commit);
			}
			Assertions.assertNull(bizTable.find(bytes(6)));
			// 验证 gcRevokedFences 推进了库侧单调底线：旧 epoch=100 即使墓碑已清理也绝不可被迟到 activate 复活
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class,
					() -> db.activateFenceSlot(dep, 100L, 0));
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, 100L, 0, 1L);
				bizTable.replace(tx, bytes(5), bytes(555));
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, tx::commit);
			}
			Assertions.assertNull(bizTable.find(bytes(5)));
		} finally {
			env.stopAll();
		}
	}

	@Test
	void testGcmLeaseCoordinatorViaDbh2ProviderAndRemoteCommitServer(@TempDir Path tempDir) throws Exception {
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		Dbh2AgentManager commitServer = null;
		GcmLeaseCoordinator coord = null;
		try {
			// 启动独立远程 CommitServer（动态端口 0），供 GcmLeaseCoordinator 以 LocalCommit=false 方式接入
			var serverCfg = new Config();
			serverCfg.setServiceManager("disable");
			var svc = new ServiceConf();
			svc.addAcceptor(new Acceptor(0, "127.0.0.1"));
			serverCfg.getServiceConfMap().put("Zeze.Dbh2.Commit", svc);
			commitServer = Dbh2AgentManager.newCommitServerManager(serverCfg, 105);
			commitServer.start();
			var endpoint = commitServer.commitServiceAcceptor();

			// 构造 GCM Config（指向 Dbh2 + 远程 CommitServer）
			var gcmXml = tempDir.resolve("gcm-dbh2.xml");
			Files.writeString(gcmXml, """
					<?xml version="1.0" encoding="utf-8"?>
					<zeze>
						<DatabaseConf Name="" DatabaseType="Dbh2" DatabaseUrl="dbh2://127.0.0.1:11000/dbh2TestDb"/>
						<CustomizeConf Name="Dbh2Config" LocalCommit="false" CommitServerAddress="%s:%d"/>
					</zeze>
					""".formatted(endpoint.getKey(), endpoint.getValue()));
			var gcmCfg = Config.load(gcmXml.toString());
			coord = GcmLeaseCoordinator.open(gcmCfg, null, null, "dbh2-gcm-dep", 0, 1, "shardCount=1",
					30_000, 35_000, 4);

			long ep1 = coord.allocateEpochAndRegister(10, 1001L);
			long ep2 = coord.allocateEpochAndRegister(11, 1002L);
			Assertions.assertTrue(ep2 > ep1);

			// 业务侧使用 env.database 激活 ep1 并成功提交
			var db = requireNonNull(env.database);
			var bizTable = env.tables.getFirst();
			db.activateFenceSlot("dbh2-gcm-dep", ep1, 0);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, "dbh2-gcm-dep", ep1, 0, 1L);
				bizTable.replace(tx, bytes(10), bytes(100));
				tx.commit();
			}
			Assertions.assertEquals(bytes(100), bizTable.find(bytes(10)));

			// GCM 控制面通过 Dbh2Provider + 远程 CommitServer 执行 D-Direct 同步吊销
			coord.getControlPlane().markLeaseRevokedAndFence(
					coord.getDeploymentId(), coord.getShardIndex(), coord.getGcmTerm(),
					ep1, coord.getFenceSlotCount(), false);
			Assertions.assertTrue(coord.isEpochRevoked(ep1));

			// 被吊销的 ep1 再次提交必须失败并回滚业务数据
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, "dbh2-gcm-dep", ep1, 0, 2L);
				bizTable.replace(tx, bytes(10), bytes(777));
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, tx::commit);
			}
			Assertions.assertEquals(bytes(100), bizTable.find(bytes(10)));

			// 通过 LocalCommit=false 客户端验证 supportsLeaseFence()==true 且远程 CommitServer 透传 FenceRejectedException
			var remoteProvider = new Dbh2Provider();
			var remoteDb = remoteProvider.createDatabase(null, gcmCfg, gcmCfg.getDatabaseConfMap().get(""));
			remoteProvider.start();
			try {
				Assertions.assertTrue(remoteDb.supportsLeaseFence(),
						"Dbh2 LocalCommit=false with remote CommitServer must support lease fence");
				try (var tx = remoteDb.beginTransaction()) {
					remoteDb.checkAndAdvanceFence(tx, "dbh2-gcm-dep", ep1, 0, 3L);
					Assertions.assertThrows(LeaseFence.FenceRejectedException.class, tx::commit);
				}
			} finally {
				remoteDb.close();
				remoteProvider.stop();
			}
		} finally {
			if (coord != null)
				coord.close();
			if (commitServer != null)
				commitServer.stop();
			env.stopAll();
		}
	}

	@Test
	void testSplitFenceBucketsOrderFloorCheckAtTail() {
		// R10 F2: _ZezeLeaseFence_ 分裂后，activateFenceSlot 跨 floor 桶与 slot 桶时，
		// CommitRocks.buildTransactionState 必须把 eFenceCheckFloor 桶排在 fenceBuckets 末尾，
		// 确保 slot 桶先 apply 再释放 floor 共享锁，防止并发 gcRevokedFences 推进底线漏删并复活旧代次。
		var batches = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();

		var floorPb = new Zeze.Builtin.Dbh2.BPrepareBatch.Data();
		floorPb.setTable(LeaseFence.TABLE_NAME);
		floorPb.getBatch().getFenceGuards().put(
				new Zeze.Net.Binary(LeaseFence.encodeKvFloorKey("dep")),
				AbstractDbh2.eFenceCheckFloor);
		batches.getDatas().put("bucket-floor-A", floorPb);

		var slotPb = new Zeze.Builtin.Dbh2.BPrepareBatch.Data();
		slotPb.setTable(LeaseFence.TABLE_NAME);
		slotPb.getBatch().getFenceGuards().put(
				new Zeze.Net.Binary(LeaseFence.encodeKvFenceKey("dep", 5L, 0)),
				AbstractDbh2.eFenceActivateIfAbsent);
		batches.getDatas().put("bucket-slot-B", slotPb);

		var state = CommitRocks.buildTransactionState(batches);
		Assertions.assertEquals(java.util.List.of("bucket-slot-B", "bucket-floor-A"), state.getFenceBuckets(),
				"R10 F2: eFenceCheckFloor bucket must be placed strictly after slot fence buckets");
	}
}
