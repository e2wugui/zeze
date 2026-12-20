package Zeze.Raft;

import static java.util.Objects.requireNonNull;

import java.nio.file.Path;
import java.util.Date;
import java.util.List;

import Zeze.Builtin.ServiceManagerWithRaft.Login;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Raft.RocksRaft.Changes;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Raft.RocksRaft.RocksMode;
import Zeze.Raft.RocksRaft.TestFlushRetryApply.BListBean;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;
import harness.FastServerIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;

/** 实际生成和恢复RocksDB快照，验证跨节点及旧版表名的请求去重；不启动网络服务。 */
@Fast
public class TestRaftSnapshotRequestDedup {
	// 号段growth=2：source与target各占一个相邻raftName（跨节点语义需要两个不同名字）。
	private static final int SOURCE_ID = FastServerIds.TEST_RAFT_SNAPSHOT_REQUEST_DEDUP;
	private static final String templateName = "tSnapshotRequestDedup";
	private static final String clientId = "test.snapshotRequestDedup";
	private static final Binary rpcResult = new Binary(new byte[]{1, 2, 3});

	@TempDir
	Path dbHome;

	@BeforeEach
	public void setUp() {
		Task.tryInitThreadPool();
		Rocks.registerLog(() -> new Zeze.Raft.RocksRaft.LogList1<>(Integer.class));
	}

	private Rocks newRocks(int serverId, Path home) throws Exception {
		var rocks = new Rocks(RaftHeadlessSupport.raftName(serverId), RocksMode.Pessimism,
				RaftHeadlessSupport.newRaftConfig(serverId, home.toString()), new Config());
		rocks.registerTableTemplate(templateName, Integer.class, BListBean.class);
		return rocks;
	}

	private Changes applyUniqueEntry(Rocks rocks) throws Exception {
		return applyUniqueEntry(rocks, clientId, rpcResult, 10);
	}

	private Changes applyUniqueEntry(Rocks rocks, String client, Binary result, int first) throws Exception {
		var table = requireNonNull(rocks.<Integer, BListBean>getTableTemplate(templateName)).openTable(0);
		RaftHeadlessSupport.seedStorage(table, 1, first, 20);
		var changes = RaftHeadlessSupport.captureUniqueChanges(rocks, table, client, result);
		// 直接 saveLog 不推进 lastIndex，快照裁剪第 0 条日志后，预投票就会读到空的日志尾。
		var raft = requireNonNull(rocks.getRaft());
		var append = new AppendEntries();
		append.Argument.setTerm(1);
		append.Argument.setLeaderId(RaftHeadlessSupport.raftName(SOURCE_ID + 2));
		append.Argument.setLeaderCommit(1);
		append.Argument.getEntries().add(new Binary(new RaftLog(1, 1, changes).encode()));
		raft.lock();
		try {
			var seq = raft.getLogSequence();
			assertEquals(0, seq.followerOnAppendEntries(append));
			assertTrue(append.Result.getSuccess());
			assertEquals(1, seq.getLastIndex());
			assertEquals(1, seq.getCommitIndex());
			assertEquals(1, seq.getLastApplied());
		} finally {
			raft.unlock();
		}
		assertApplied(rocks, RaftHeadlessSupport.newRetriedRpc(changes, client), result);
		return changes;
	}

	private void snapshot(Rocks rocks, String file) throws Exception {
		assertTrue(rocks.snapshot(dbHome.resolve(file).toString()).success);
		var raft = requireNonNull(rocks.getRaft());
		raft.lock();
		try {
			// 直接执行预投票读取路径，无需等待后台选举定时器触发。
			var tail = raft.getLogSequence().lastRaftLogTermIndex();
			assertEquals(1, tail.getIndex());
			assertEquals(1, tail.getTerm());
		} finally {
			raft.unlock();
		}
	}

	private static void assertApplied(Rocks rocks, Login rpc, Binary result) throws Exception {
		var state = requireNonNull(rocks.getRaft()).getLogSequence().tryGetRequestState(rpc);
		assertNotNull(state);
		assertTrue(state.isApplied(), "重复请求必须命中已应用的终态");
		assertEquals(result, state.getRpcResult(), "重试必须回放原应答");
	}

	private static byte[] requestKey(Login rpc) {
		var key = ByteBuffer.Allocate();
		rpc.getUnique().encode(key);
		return key.CopyIf();
	}

	private static String legacyTableName(String name, Changes changes) {
		return LogSequence.makeUniqueRequestTableName(name,
				LogSequence.toUniqueRequestKey(new Date(changes.getCreateTime())));
	}

	@Test
	public void testCrossNodeSnapshotKeepsAppliedRequests() throws Exception {
		try (var source = newRocks(SOURCE_ID, dbHome.resolve("source"));
			 var target = newRocks(SOURCE_ID + 1, dbHome.resolve("target"))) {
			var changes = applyUniqueEntry(source);
			var old = applyUniqueEntry(target, "old.client", new Binary(new byte[]{9}), 99);
			var seq = requireNonNull(target.getRaft()).getLogSequence();
			assertSame(UniqueRequestState.NOT_FOUND,
					seq.tryGetRequestState(RaftHeadlessSupport.newRetriedRpc(changes, clientId)));
			var before = requireNonNull(target.<Integer, BListBean>getTableTemplate(templateName)).openTable(0);
			assertEquals(List.of(99, 20, 30), RaftHeadlessSupport.readStorage(before, 1));
			snapshot(source, "snapshot.zip");
			target.loadSnapshot(requireNonNull(source.getRaft()).getLogSequence().getCommittedSnapshotFile());
			assertApplied(target, RaftHeadlessSupport.newRetriedRpc(changes, clientId), rpcResult);
			assertSame(UniqueRequestState.NOT_FOUND,
					seq.tryGetRequestState(RaftHeadlessSupport.newRetriedRpc(old, "old.client")));
			var table = requireNonNull(target.<Integer, BListBean>getTableTemplate(templateName)).openTable(0);
			assertEquals(List.of(10, 20, 30), RaftHeadlessSupport.readStorage(table, 1));
			assertEquals(1, requireNonNull(target.readAppliedWatermark()).index());
		}
	}

	@Regression
	@Test
	public void testLegacySnapshotMigratesAllRequestsAndPreservesCurrentResult() throws Exception {
		try (var source = newRocks(SOURCE_ID, dbHome.resolve("source"));
			 var target = newRocks(SOURCE_ID + 1, dbHome.resolve("target"))) {
			var changes = applyUniqueEntry(source);
			// 已退役节点的旧前缀也需识别，不能仅迁移当前配置内的节点名。
			var oldName = legacyTableName("retired.node.test", changes);
			var oldTable = source.openTable(oldName);
			var oldResult = new Binary(new byte[]{4, 5, 6});
			changes.setRpcResult(oldResult);
			var value = ByteBuffer.Allocate();
			new UniqueRequestState(new RaftLog(1, 1, changes), true).encode(value);
			changes.setRpcResult(rpcResult);
			var rpc = RaftHeadlessSupport.newRetriedRpc(changes, clientId);
			// 超过单批上限，覆盖多批迁移及相同key不覆盖已有新格式结果。
			for (int id = 1; id <= 1026; id++) {
				rpc.getUnique().setRequestId(id);
				oldTable.put(requestKey(rpc), value.CopyIf());
			}
			snapshot(source, "legacy.snapshot.zip");
			target.loadSnapshot(requireNonNull(source.getRaft()).getLogSequence().getCommittedSnapshotFile());
			rpc.getUnique().setRequestId(1);
			assertApplied(target, rpc, rpcResult);
			for (int id = 2; id <= 1026; id++) {
				rpc.getUnique().setRequestId(id);
				assertApplied(target, rpc, oldResult);
			}
			assertFalse(requireNonNull(target.getStorage()).getTableMap().containsKey(oldName), "迁移完成后删除旧表");
		}
	}

	@Regression
	@Test
	public void testLocalLegacyTableMigratesDuringIncrementalRecoveryAndExpires() throws Exception {
		var home = dbHome.resolve("local");
		Changes changes;
		String oldName;
		try (var rocks = newRocks(SOURCE_ID, home)) {
			changes = applyUniqueEntry(rocks);
			oldName = legacyTableName(requireNonNull(rocks.getRaft()).getName(), changes);
			var rpc = RaftHeadlessSupport.newRetriedRpc(changes, clientId);
			var key = requestKey(rpc);
			var oldTable = rocks.openTable(oldName);
			var value = ByteBuffer.Allocate();
			new UniqueRequestState(new RaftLog(1, 1, changes), true).encode(value);
			oldTable.put(key, value.CopyIf());
			// 模拟升级前仅有节点前缀存根的状态库。
			for (var table : requireNonNull(rocks.getStorage()).getTableMap().values()) {
				if (table.getName().contains(".unique.") && !table.getName().equals(oldName))
					table.delete(key);
			}
			rocks.openTable(oldName + ".suffix").put(key, value.CopyIf()); // 非法日期表不得误删。
			snapshot(rocks, "local.snapshot.zip");
		}
		try (var rocks = newRocks(SOURCE_ID, home)) {
			assertEquals(1, requireNonNull(rocks.getRaft()).getLogSequence().getLastApplied(), "有效水位走增量恢复");
			var rpc = RaftHeadlessSupport.newRetriedRpc(changes, clientId);
			assertApplied(rocks, rpc, rpcResult);
			assertFalse(requireNonNull(rocks.getStorage()).getTableMap().containsKey(oldName), "开库时迁移本地旧表");
			rocks.removeExpiredUniqueStubTables(changes.getCreateTime() + 86_400_000L);
			assertNull(rocks.getUniqueAppliedStub(rpc), "新格式表也按日期过期");
			assertTrue(rocks.getStorage().getTableMap().containsKey(oldName + ".suffix"));
			assertNotNull(rocks.readAppliedWatermark());
			var table = requireNonNull(rocks.<Integer, BListBean>getTableTemplate(templateName)).openTable(0);
			assertEquals(List.of(10, 20, 30), RaftHeadlessSupport.readStorage(table, 1));
		}
	}
}
