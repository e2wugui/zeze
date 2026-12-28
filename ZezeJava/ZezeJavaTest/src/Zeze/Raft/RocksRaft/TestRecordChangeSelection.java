package Zeze.Raft.RocksRaft;

import java.nio.file.Path;
import Zeze.Builtin.TestRocks.BValue;
import Zeze.Config;
import Zeze.Raft.RaftLog;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.Action0;
import Zeze.Util.Task;
import harness.Fast;
import harness.FastServerIds;
import harness.RaftTestConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestRecordChangeSelection {
	private Rocks rocks;
	private Table<Integer, BValue> table;

	@BeforeEach
	void open(@TempDir Path directory) throws Exception {
		Task.tryInitThreadPool();
		int id = FastServerIds.TEST_RECORD_CHANGE_SELECTION;
		var config = RaftTestConfig.newRaftConfig(id, directory.resolve("raft").toString());
		rocks = new Rocks(RaftTestConfig.raftName(id), RocksMode.Pessimism, config, new Config());
		Rocks.registerLog(() -> new LogMap1<>(Integer.class, Integer.class));
		Rocks.registerLog(() -> new LogMap2<>(Integer.class, BValue.class));
		rocks.registerTableTemplate("ChangeSelection", Integer.class, BValue.class);
		table = requireNonNull(rocks.<Integer, BValue>getTableTemplate("ChangeSelection")).openTable();
		seed();
	}

	@AfterEach
	void close() {
		if (rocks != null)
			rocks.close();
	}

	// 不启动网络。非 leader 在收集 Changes 后返回 RaftRetry，直接检查提交时选中的日志树。
	private Changes.Record captureAndReplay(Action0 action) throws Exception {
		var transaction = new Transaction[1];
		var wire = ByteBuffer.Allocate();
		assertEquals(Zeze.Transaction.Procedure.RaftRetry, rocks.newProcedure(() -> {
			var txn = Transaction.requireCurrent();
			transaction[0] = txn;
			action.run();
			// RaftRetry 触发回滚时保存点仍可见。退出事务再编码会丢失新放入 Bean 的字段修改。
			txn.runWhileRollback(() -> requireNonNull(txn.getChanges()).encode(wire));
			return 0;
		}).call());
		var changes = requireNonNull(transaction[0].getChanges());
		assertEquals(1, changes.getRecords().size());
		var replay = new Changes(rocks);
		replay.decode(ByteBuffer.Wrap(wire.Copy()));
		rocks.followerApply(replay, new RaftLog(1, 1, replay));
		return requireNonNull(changes.getRecords().get(new TableKey(table.getName(), 1)));
	}

	private void seed() throws Exception {
		var value = new BValue();
		value.getMapBean().put(2, new BValue());
		value.getMapInt().put(3, 30);
		var key = ByteBuffer.Allocate();
		table.encodeKey(key, 1);
		var data = ByteBuffer.Allocate();
		value.encode(data);
		table.getRocksTable().put(key.Copy(), data.Copy());
	}

	@Test
	void replacementSupersedesEarlierEdits() throws Exception {
		var replacement = new BValue();
		var record = captureAndReplay(() -> {
			var old = requireNonNull(table.get(1));
			old.setInt(10);
			requireNonNull(old.getMapBean().get(2)).setInt(20);
			table.put(1, replacement);
			replacement.setInt(30);
		});
		assertEquals(Changes.Record.Put, record.getState());
		assertSame(replacement, record.getPutValue());
		assertTrue(record.getLogBeans().containsKey(replacement));
		assertEquals(3, record.getLogBeans().size(), "收集阶段保留原值、替换值和记录操作的日志");
		assertTrue(record.getLogBean().isEmpty());
		var applied = requireNonNull(table.selectDirty(1));
		assertEquals(30, applied.getInt());
		assertNull(applied.getMapBean().get(2));
	}

	@Test
	void removalDiscardsFieldEdits() throws Exception {
		var record = captureAndReplay(() -> {
			requireNonNull(table.get(1)).setInt(10);
			table.remove(1);
		});
		assertEquals(Changes.Record.Remove, record.getState());
		assertNull(record.getPutValue());
		assertNull(table.selectDirty(1));
		assertFalse(record.getLogBeans().isEmpty());
		assertTrue(record.getLogBean().isEmpty());
	}

	@Test
	void editReplaysOnlyCommittedNestedChanges() throws Exception {
		var record = captureAndReplay(() -> {
			var value = requireNonNull(table.get(1));
			var child = requireNonNull(value.getMapBean().get(2));
			child.setInt(42);
			assertEquals(-1, rocks.newProcedure(() -> {
				child.setInt(99);
				assertEquals(99, child.getInt());
				return -1;
			}).call());
			assertEquals(42, child.getInt());
			assertEquals(0, rocks.newProcedure(() -> {
				value.getMapInt().remove(3);
				value.getMapInt().put(4, 40);
				value.getMapBean().put(5, new BValue());
				requireNonNull(value.getMapBean().get(5)).setInt(50);
				return 0;
			}).call());
		});
		assertEquals(Changes.Record.Edit, record.getState());
		assertNull(record.getPutValue());
		assertEquals(1, record.getLogBean().size());

		var applied = requireNonNull(table.selectDirty(1));
		assertEquals(42, requireNonNull(applied.getMapBean().get(2)).getInt());
		assertNull(applied.getMapInt().get(3));
		assertEquals(40, applied.getMapInt().get(4));
		assertEquals(50, requireNonNull(applied.getMapBean().get(5)).getInt());
	}
}
