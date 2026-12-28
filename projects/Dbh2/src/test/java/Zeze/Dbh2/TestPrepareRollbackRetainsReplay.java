package Zeze.Dbh2;

import harness.Extra;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Commit.BTransactionState;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Net.RpcTimeoutException;
import Zeze.Raft.RaftRpc;
import Zeze.Transaction.EmptyBean;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.io.TempDir;

/** prepare 失败后的 undo 必须经全部桶确认才删重放记录；在途登记始终释放，供既有 redo 接管。 */
@Extra
public class TestPrepareRollbackRetainsReplay {
	private static final String COMMIT_ROCKS_HOME_PROPERTY = "Dbh2CommitRocksHome";

	private static final String RAFT_REACHABLE = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19290"/>
				<node Host="127.0.0.1" Port="19291"/>
				<node Host="127.0.0.1" Port="19292"/>
			</raft>
			""";

	private static final String RAFT_UNREACHABLE = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19295"/>
				<node Host="127.0.0.1" Port="19296"/>
				<node Host="127.0.0.1" Port="19297"/>
			</raft>
			""";

	private static Dbh2Agent fakeAgent(String raftXml, AtomicInteger undoFailure) throws Exception {
		return new Dbh2Agent(raftXml) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(
					BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				tcs.setResult(new PrepareBatch(batch));
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> undoBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				if (undoFailure.get() == 1)
					tcs.setException(RpcTimeoutException.getInstance());
				else {
					var result = new UndoBatch();
					if (undoFailure.get() == 2)
						result.setResultCode(Zeze.Transaction.Procedure.RaftRetry);
					if (undoFailure.get() == 3)
						throw new IllegalStateException("undo send failed");
					tcs.setResult(result);
				}
				return tcs;
			}
		};
	}

	private static int inflightCount(CommitRocks rocks) throws Exception {
		Field field = CommitRocks.class.getDeclaredField("inFlightTids");
		field.setAccessible(true);
		return ((java.util.Set<?>)field.get(rocks)).size();
	}

	private static int countEntries(CommitRocks rocks, String fieldName) throws Exception {
		Field field = CommitRocks.class.getDeclaredField(fieldName);
		field.setAccessible(true);
		var table = (Zeze.Util.RocksDatabase.Table)field.get(rocks);
		try (var it = table.iterator()) {
			int count = 0;
			for (it.seekToFirst(); it.isValid(); it.next())
				++count;
			return count;
		}
	}

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(ints = {1, 2, 3})
	public void testPrepareTimeoutUndoFailureRetainsReplay(int failure, @TempDir Path tempDir) throws Exception {
		Zeze.Util.Task.tryInitThreadPool();
		var undoFailure = new AtomicInteger(failure);
		var reachable = fakeAgent(RAFT_REACHABLE, new AtomicInteger());
		var unreachable = fakeAgent(RAFT_UNREACHABLE, undoFailure);
		var agents = Map.of(RAFT_REACHABLE, reachable, RAFT_UNREACHABLE, unreachable);
		var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				return agents.get(raftConfig);
			}
		};
		var maxTimeField = Dbh2Config.class.getDeclaredField("prepareMaxTime");
		maxTimeField.setAccessible(true);
		maxTimeField.setLong(host.getDbh2Config(), -1);

		var priorHome = System.getProperty(COMMIT_ROCKS_HOME_PROPERTY);
		System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, tempDir.resolve("CommitRocks").toString());
		CommitRocks rocks;
		try {
			rocks = new CommitRocks(host, 833);
		} finally {
			if (null != priorHome)
				System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, priorHome);
			else
				System.clearProperty(COMMIT_ROCKS_HOME_PROPERTY);
		}
		try {
			var batches = new BPrepareBatches.Data();
			batches.getDatas().put(RAFT_REACHABLE, new BPrepareBatch.Data("", "database", "table1", 1L, 1L, null));
			batches.getDatas().put(RAFT_UNREACHABLE, new BPrepareBatch.Data("", "database", "table1", 2L, 1L, null));

			var ex = Assertions.assertThrows(RuntimeException.class,
					() -> rocks.commitDecide("127.0.0.1", 1, batches));
			Assertions.assertTrue(ex.getMessage().contains("max prepare time"),
					"超时异常必须是主异常（undo 失败挂 suppressed），实际: " + ex);
			Assertions.assertTrue(ex.getSuppressed().length > 0, "undo 失败必须挂到超时异常的 suppressed");

			Assertions.assertEquals(0, inflightCount(rocks), "超时分支必须移除在途登记");
			Assertions.assertEquals(1, countEntries(rocks, "commitIndex"), "undo 未确认时必须保留重放索引");
			Assertions.assertEquals(1, countEntries(rocks, "commitPoint"), "undo 未确认时必须保留参与方记录");

			undoFailure.set(0);
			var redo = CommitRocks.class.getDeclaredMethod("redoTimer");
			redo.setAccessible(true);
			redo.invoke(rocks);
			Assertions.assertEquals(0, countEntries(rocks, "commitIndex"), "恢复后 redo 应完成 undo 并删除索引");
			Assertions.assertEquals(0, countEntries(rocks, "commitPoint"), "全部确认后才删除记录");
		} finally {
			rocks.close();
			host.close();
			reachable.close();
			unreachable.close();
		}
	}
}
