package Zeze.Raft;

import org.jspecify.annotations.Nullable;

import Zeze.Raft.RocksRaft.Record.RootInfo;

import static java.util.Objects.requireNonNull;

import java.io.File;

import harness.Fast;
import harness.Regression;
import harness.ForkedJvm;
import harness.ForkedJvmExtension;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import Zeze.Builtin.GlobalCoordinatorWithRaft.BAcquiredState;
import Zeze.Config;
import Zeze.Raft.RocksRaft.Bean;
import Zeze.Raft.RocksRaft.Changes;
import Zeze.Raft.RocksRaft.Log;
import Zeze.Raft.RocksRaft.Record;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Raft.RocksRaft.RocksMode;
import Zeze.Raft.RocksRaft.Table;
import Zeze.Raft.RocksRaft.Transaction;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Util.Task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RocksRaft Transaction.leaderApply 的非Flush Throwable兜底（FND7-15）。
 * follower侧确立了"宁死不糊"原则：Rocks.followerApply对非FlushException的Throwable
 * 统一fatalKill。leader侧旧实现只catch FlushException——生成leaderApplyNoRecursive的
 * ClassCast/NPE、lastSavepoint的IllegalStateException等一路穿到后台apply线程的
 * uncaughtHandler（仅记日志），applyFuture在finally置null后同条目反复重入重抛：
 * lastApplied永久楔死且无fatalKill，leader持续复制提交并对外提供停在楔死点的
 * 过期读（静默落后），换主后需要InstallSnapshot追赶。
 * 修复：外层对齐follower侧catch(Throwable)→fatalKill。FlushException的pendingFlush
 * 重试语义不变。
 * 直接构造Rocks（不start server），用leaderApplyNoRecursive抛IllegalStateException的
 * bean注入确定性失败：旧代码下异常从leaderApply穿出（测试以未捕获异常失败），
 * 修复后执行完整fatalKill并halt子JVM，由父测试核对回调和退出状态。
 */
@Fast
@Regression
@ForkedJvm(timeoutSeconds = 45)
public class TestLeaderApplyFatalKill {
	private static final String raftName = "127.0.0.1:17690";
	private static final String dbHome = "TestLeaderApplyFatalKill.raft";
	private static final String templateName = "tLeaderApplyThrow";

	// 显式DbHome；3节点仅是Raft构造的配置要求，本测试不启动server，不占用任何端口。
	private static RaftConfig newRaftConfig() {
		return RaftConfig.loadFromString("""
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="127.0.0.1:17690" DbHome="TestLeaderApplyFatalKill.raft">
					<node Host="127.0.0.1" Port="17690"/>
					<node Host="127.0.0.1" Port="17691"/>
					<node Host="127.0.0.1" Port="17692"/>
				</raft>
				""");
	}

	// 托管int变量的最小bean：leaderApplyNoRecursive注入确定性失败（模拟生成代码缺陷/
	// 框架不变量破坏导致的非Flush Throwable）。
	public static final class BThrowBean extends Bean {
		private int _int;

		public int getInt() {
			if (!isManaged())
				return _int;
			var txn = Transaction.getCurrent();
			if (txn == null)
				return _int;
			var log = txn.getLog(objectId() + 1);
			if (log == null)
				return _int;
			return ((Zeze.Raft.RocksRaft.Log1.LogInt)log).value;
		}

		public void setInt(int value) {
			if (!isManaged()) {
				_int = value;
				return;
			}
			requireNonNull(Transaction.getCurrent()).putLog(new Zeze.Raft.RocksRaft.Log1.LogInt(this, 1, value));
		}

		@Override
		public Bean copy() {
			throw new UnsupportedOperationException();
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteInt(_int);
		}

		@Override
		public void decode(IByteBuffer bb) {
			_int = bb.ReadInt();
		}

		@Override
		protected void initChildrenRootInfo(@Nullable RootInfo root) {
		}

		@Override
		public void followerApply(Log log) {
			if (log.getVariableId() == 1)
				_int = ((Zeze.Raft.RocksRaft.Log1.LogInt)log).value;
		}

		@Override
		public void leaderApplyNoRecursive(Log vlog) {
			if (vlog.getVariableId() == 1)
				throw new IllegalStateException("injected leaderApplyNoRecursive failure (FND7-15)");
		}
	}

	@BeforeEach
	public void setUp() {
		Task.tryInitThreadPool();
		LogSequence.deletedDirectoryAndCheck(new File(dbHome), 100);
	}

	@AfterEach
	public void tearDown() {
		LogSequence.deleteDirectory(new File(dbHome)); // best-effort
	}

	@Test
	@ForkedJvm.ExpectHalt("leaderApply divergence, fatalKill")
	public void testLeaderApplyThrowableFatalKills() throws Exception {
		try (var rocks = new Rocks(raftName, RocksMode.Pessimism, newRaftConfig(), new Config())) {
			rocks.registerTableTemplate(templateName, Integer.class, BThrowBean.class);
			var raft = rocks.getRaft();
			var table = requireNonNull(rocks.<Integer, BThrowBean>getTableTemplate(templateName)).openTable(0);

			// 直写存储层做初始数据，事务内走Edit路径（日志的belong是bean本身，
			// leaderApply的日志迭代会调到bean的leaderApplyNoRecursive）。
			var seed = table.newValue();
			seed.setInt(10); // 未托管，直接修改
			var keyBB = ByteBuffer.Allocate();
			table.encodeKey(keyBB, 1);
			var valBB = ByteBuffer.Allocate();
			seed.encode(valBB);
			table.getRocksTable().put(keyBB.CopyIf(), valBB.CopyIf());

			// 捕获带修改的Changes（非leader：appendLog抛RaftRetry，过程按失败返回，
			// 但日志与accessedRecords已收集在事务对象上——即真实leader上apply前的现场）。
			final Transaction[] ts = new Transaction[1];
			var rc = rocks.newProcedure(() -> {
				ts[0] = requireNonNull(Transaction.getCurrent());
				requireNonNull(table.get(1)).setInt(42);
				return 0L;
			}).call();
			assertEquals(Zeze.Transaction.Procedure.RaftRetry, rc); // not leader
			Changes changes = ts[0].getChanges();
			assertNotNull(changes);
			changes.encode(ByteBuffer.Allocate()); // 对齐真实路径：解析出Record.table

			requireNonNull(raft).addAtFatalKill(() -> {
				assertTrue(raft.isShutdown, "fatalKill marks isShutdown");
				ForkedJvmExtension.fatalCallbackPassed();
			});

			// 修复前：IllegalStateException从leaderApply穿出（真实路径上穿到后台apply
			// 线程仅记日志，lastApplied永久楔死）；修复后：fatalKill并halt，不再继续返回。
			ts[0].leaderApply(changes, new RaftLog(1, 2, changes));
			ForkedJvmExtension.unexpectedReturn();
		}
	}

	@Test
	@ForkedJvm.ExpectHalt("leaderApply divergence, fatalKill")
	public void testLeaderApplyEditOnRemovedRecordFatalKills() throws Exception {
		try (var rocks = new Rocks(raftName, RocksMode.Pessimism, newRaftConfig(), new Config())) {
			rocks.registerTableTemplate("tLeaderApplyEditDiverge", Integer.class, BAcquiredState.class);
			var raft = requireNonNull(rocks.getRaft());
			var table = requireNonNull(rocks.<Integer, BAcquiredState>getTableTemplate("tLeaderApplyEditDiverge"))
					.openTable(0);

			// 写入初始记录，使后续事务构造 Edit（无 PutLog）变更。
			var seed = new BAcquiredState(1);
			var keyBB = ByteBuffer.Allocate();
			table.encodeKey(keyBB, 1);
			var valBB = ByteBuffer.Allocate();
			seed.encode(valBB);
			table.getRocksTable().put(keyBB.CopyIf(), valBB.CopyIf());

			final Transaction[] ts = new Transaction[1];
			var rc = rocks.newProcedure(() -> {
				ts[0] = requireNonNull(Transaction.getCurrent());
				requireNonNull(table.get(1)).setState(2);
				return 0L;
			}).call();
			assertEquals(Zeze.Transaction.Procedure.RaftRetry, rc);
			Changes changes = ts[0].getChanges();
			assertNotNull(changes);
			changes.encode(ByteBuffer.Allocate());

			// 模拟未决 Remove 日志抢先通过 followerApply 将同键 Record.value 置为 null。
			var record = requireNonNull(table.getLruCache()).get(1);
			assertNotNull(record);
			record.setValue(null);

			raft.addAtFatalKill(() -> {
				assertTrue(raft.isShutdown, "fatalKill marks isShutdown");
				ForkedJvmExtension.fatalCallbackPassed();
			});

			// 修复前：Edit 对 null Record 静默将 null（delete）flush 进磁盘并返回成功；
			// 修复后：检测到 Edit 目标记录已分歧，立即 fatalKill。
			ts[0].leaderApply(changes, new RaftLog(1, 2, changes));
			ForkedJvmExtension.unexpectedReturn();
		}
	}
}
