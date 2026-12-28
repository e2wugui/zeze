package Zeze.Dbh2.Master;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.CreateDatabase;
import Zeze.Builtin.Dbh2.Master.EndMove;
import Zeze.Builtin.Dbh2.Master.EndSplit;
import Zeze.Builtin.Dbh2.Master.GetBuckets;
import Zeze.Builtin.Dbh2.Master.LocateBucket;
import Zeze.Builtin.Dbh2.Master.Register;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Raft.RaftConfig;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归测试：Master 元数据控制面加固（P0-1 活桶保护/多级分裂、P0-2 主表不重叠不变式、P1-M4/P2-M1/M2/M3）。
 */
@Fast
public class TestDbh2MasterHardening {

	private static Binary key(int i) {
		return new Binary(new byte[]{(byte)i});
	}

	private static BBucketMeta.Data bucket(Binary first, Binary last, int port) {
		var meta = new BBucketMeta.Data();
		meta.setDatabaseName("db1");
		meta.setTableName("t1");
		meta.setKeyFirst(first);
		meta.setKeyLast(last);
		meta.setRaftConfig("<raft Name=\"RaftName\"><node Host=\"127.0.0.1\" Port=\"" + port + "\"/></raft>");
		return meta;
	}

	private static final class ObservedMaster extends Master {
		final AtomicInteger destroyLookups = new AtomicInteger();

		ObservedMaster(Path home) throws Exception {
			super(home.toString(), new Config());
		}

		@Override
		public @Nullable Manager findManagerByIdentity(String identity) {
			destroyLookups.incrementAndGet();
			return null;
		}
	}

	private static Object agedEntry(BBucketMeta.Data target, @Nullable String sourceRaft) throws Exception {
		var type = Class.forName("Zeze.Dbh2.Master.MasterDatabase$AgedEntry");
		var ctor = type.getDeclaredConstructor(BBucketMeta.Data.class, long.class, String.class);
		ctor.setAccessible(true);
		return ctor.newInstance(target.copy(), 600_000L, sourceRaft);
	}

	private static boolean invokeRecycle(MasterDatabase db, Object aged) throws Exception {
		var m = MasterDatabase.class.getDeclaredMethod("recycleDeadSplitting", String.class, aged.getClass());
		m.setAccessible(true);
		return (Boolean)m.invoke(db, "t1", aged);
	}

	@Test
	public void testRecycleNeverDestroysLiveMainTableBucketOrMultiLevelChild(@TempDir Path tempDir) throws Exception {
		var master = new ObservedMaster(tempDir);
		try {
			var db = new MasterDatabase(master, "db1");
			try {
				var main = new MasterTable.Data();
				var split = new MasterTable.Data();
				db.getTables().put("t1", main);
				db.getSplitting().put("t1", split);

				// 场景 A（P0-1 硬不变量）：目标桶已服役于 mainTable（即便源桶已替换），绝不得销毁
				var liveTarget = bucket(key(5), Binary.Empty, 19702);
				liveTarget.getHost2Raft().put("m1", "127.0.0.1_19702");
				main.getBuckets().put(key(5), liveTarget);
				split.getBuckets().put(key(5), liveTarget);
				var deadSourceId = RaftConfig.loadFromString(bucket(key(0), Binary.Empty, 19701).getRaftConfig()).getSortedNames();
				assertFalse(invokeRecycle(db, agedEntry(liveTarget, deadSourceId)),
						"live mainTable bucket must NEVER be recycled/destroyed");
				assertEquals(0, master.destroyLookups.get());

				// 场景 B（多级分裂 A -> B -> C，A->B 尚未结算，B 在 splitting 表中覆盖 C）：C 不得被误判死信
				var b = bucket(key(2), Binary.Empty, 19703);
				var c = bucket(key(6), Binary.Empty, 19704);
				c.getHost2Raft().put("m1", "127.0.0.1_19704");
				split.getBuckets().clear();
				main.getBuckets().clear();
				main.getBuckets().put(key(0), bucket(key(0), Binary.Empty, 19700)); // 祖父 A 尚未结算
				split.getBuckets().put(key(2), b);
				split.getBuckets().put(key(6), c);
				var bId = RaftConfig.loadFromString(b.getRaftConfig()).getSortedNames();
				assertFalse(invokeRecycle(db, agedEntry(c, bId)),
						"multi-level split child whose sourceRaft is live in splittingTable must NOT be destroyed");
				assertEquals(0, master.destroyLookups.get());
			} finally {
				db.close();
			}
		} finally {
			master.close();
		}
	}

	@Test
	public void testSettleSplittingMaintainsNonOverlappingMainTableInvariant(@TempDir Path tempDir) throws Exception {
		var master = new Master(tempDir.toString(), new Config());
		try {
			var db = new MasterDatabase(master, "db1");
			try {
				var main = new MasterTable.Data();
				var split = new MasterTable.Data();
				db.getTables().put("t1", main);
				db.getSplitting().put("t1", split);

				// 场景 1：主表仅有祖父 [0, +inf)，子桶 [5, +inf) 尝试先于父分裂结算 EndMove -> 必须返回 eSplittingStaleMain
				main.getBuckets().put(key(0), bucket(key(0), Binary.Empty, 19801));
				var childMove = bucket(key(5), Binary.Empty, 19802);
				split.getBuckets().put(key(5), childMove);
				var endMove = new EndMove();
				endMove.Argument.setTo(childMove);
				assertEquals(master.errorCode(Master.eSplittingStaleMain), db.endMove(endMove),
						"out-of-order EndMove under unsettled ancestor must return eSplittingStaleMain");
				assertEquals(1, main.getBuckets().size(), "mainTable must not gain overlapping entry");
				assertNotNull(split.getBuckets().get(key(5)), "live splitting entry must be kept for retry");

				// 场景 2：主表已有 [0, 5) 与 [7, +inf)，迟到宽 EndSplit(from=[0, 5), to=[5, +inf)) 重叠 [7, +inf)
				main.getBuckets().clear();
				split.getBuckets().clear();
				main.getBuckets().put(key(0), bucket(key(0), Binary.Empty, 19801));
				main.getBuckets().put(key(7), bucket(key(7), Binary.Empty, 19804));
				var staleSplitTo = bucket(key(5), Binary.Empty, 19803);
				split.getBuckets().put(key(5), staleSplitTo);
				var endSplit = new EndSplit();
				endSplit.Argument.setFrom(bucket(key(0), key(5), 19801));
				endSplit.Argument.setTo(staleSplitTo);
				assertEquals(master.errorCode(Master.eSplittingBucketNotFound), db.endSplit(endSplit),
						"wide EndSplit overlapping higher bucket must refuse to publish overlapping to");
				assertEquals(key(5), main.getBuckets().get(key(0)).getKeyLast(),
						"parent from must be narrowed to prevent overlap");
				assertFalse(main.getBuckets().containsKey(key(5)),
						"overlapping wide to must NOT be inserted into mainTable");
			} finally {
				db.close();
			}
		} finally {
			master.close();
		}
	}

	@Test
	public void testInvalidDbNameEmptyTableAndRegisterSplittingRecovery(@TempDir Path tempDir) throws Exception {
		assertFalse(Master.isValidDatabaseName(""));
		assertFalse(Master.isValidDatabaseName(Master.MasterDbName));
		assertFalse(Master.isValidDatabaseName("."));
		assertFalse(Master.isValidDatabaseName(".."));
		assertFalse(Master.isValidDatabaseName("a/b"));
		assertFalse(Master.isValidDatabaseName("a\\b"));
		assertTrue(Master.isValidDatabaseName("app_db_1"));

		var master = new Master(tempDir.toString(), new Config());
		try {
			// 非法库名被拒
			var badCreate = new CreateDatabase();
			badCreate.Argument.setDatabase("../escape");
			assertEquals(master.errorCode(Master.eDatabaseNotFound), master.ProcessCreateDatabaseRequest(badCreate));

			// 创建合法库 + 空表：GetBuckets / LocateBucket 返回 eTableNotFound（不 NPE）
			var okCreate = new CreateDatabase();
			okCreate.Argument.setDatabase("db1");
			assertEquals(0, master.ProcessCreateDatabaseRequest(okCreate));
			var dbField = Master.class.getDeclaredField("databases");
			dbField.setAccessible(true);
			@SuppressWarnings("unchecked")
			var dbs = (java.util.concurrent.ConcurrentHashMap<String, MasterDatabase>)dbField.get(master);
			var db = dbs.get("db1");
			var emptyTable = new MasterTable.Data();
			db.getTables().put("t_empty", emptyTable);

			var gb = new GetBuckets();
			gb.Argument.setDatabase("db1");
			gb.Argument.setTable("t_empty");
			assertEquals(master.errorCode(Master.eTableNotFound), master.ProcessGetBucketsRequest(gb));

			var lb = new LocateBucket();
			lb.Argument.setDatabase("db1");
			lb.Argument.setTable("t_empty");
			lb.Argument.setKey(key(1));
			assertEquals(master.errorCode(Master.eTableNotFound), master.ProcessLocateBucketRequest(lb));

			// Register 拒绝已关闭连接；对活跃连接同时返回 splitting 表中的桶
			var closedSock = Mockito.mock(AsyncSocket.class);
			Mockito.when(closedSock.isClosed()).thenReturn(true);
			var regClosed = new Register();
			regClosed.setSender(closedSock);
			regClosed.Argument.setDbh2RaftAcceptorName("127.0.0.1");
			regClosed.Argument.setPort(22001);
			assertEquals(0, master.ProcessRegisterRequest(regClosed));
			assertEquals(null, master.findManagerByIdentity("127.0.0.1_22001"),
					"closed sender must NOT be added to managers list");

			var splitEntry = bucket(key(3), Binary.Empty, 19905);
			splitEntry.getHost2Raft().put("127.0.0.1_22002", "127.0.0.1_19905");
			db.getSplitting().computeIfAbsent("t_split", __ -> new MasterTable.Data())
					.getBuckets().put(key(3), splitEntry);
			var liveSock = Mockito.mock(AsyncSocket.class);
			Mockito.when(liveSock.isClosed()).thenReturn(false);
			var regLive = new Register();
			regLive.setSender(liveSock);
			regLive.Argument.setDbh2RaftAcceptorName("127.0.0.1");
			regLive.Argument.setPort(22002);
			assertEquals(0, master.ProcessRegisterRequest(regLive));
			assertEquals(1, regLive.Result.getDbh2Configs().size(),
					"Register must return in-flight splitting target buckets for manager rebuild");
		} finally {
			master.close();
		}
	}
}
