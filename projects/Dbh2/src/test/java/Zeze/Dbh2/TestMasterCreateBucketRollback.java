package Zeze.Dbh2;

import harness.Extra;
import harness.Fast;
import java.io.File;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.BeginMigration;
import Zeze.Config;
import Zeze.Dbh2.Master.Master;
import Zeze.Dbh2.Master.MasterDatabase;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.Net.Binary;
import Zeze.Raft.LogSequence;
import Zeze.Util.OutObject;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * MasterDatabase 创建桶与发起迁移的失败回滚：
 * beginMigration 失败后不得残留脏活跃迁移条目；createTable 失败不得残留空表条目。
 */
@Fast
@Extra
public class TestMasterCreateBucketRollback {

	@Test
	public void testBeginMigrationRollback() throws Exception {
		var home = "testMasterBeginMigrationRollback";
		LogSequence.deleteDirectory(new File(home));
		var master = new Master(home, new Config());
		var db = new MasterDatabase(master, "db1");
		try {
			var table = new MasterTable.Data();
			var src = new BBucketMeta.Data();
			src.setBucketId(1L);
			src.setEpoch(1L);
			src.setDatabaseName("db1");
			src.setTableName("t1");
			src.setKeyFirst(Binary.Empty);
			src.setKeyLast(Binary.Empty);
			table.getBuckets().put(Binary.Empty, src);
			db.getTables().put("t1", table);

			// 第一次：无 manager 可用，返回 eTooFewManager。
			Assertions.assertEquals(master.errorCode(Master.eTooFewManager), db.beginMigration(newRequest()));
			// 失败后重试必须仍为 eTooFewManager（不能残留活跃迁移导致 eMigrationActive）。
			Assertions.assertEquals(master.errorCode(Master.eTooFewManager), db.beginMigration(newRequest()));
			Assertions.assertEquals(1, table.snapshotAllBucketsIncludingMigrating().size());
		} finally {
			db.close();
			master.close();
			LogSequence.deleteDirectory(new File(home));
		}
	}

	@Test
	public void testCreateTableRollback() throws Exception {
		var home = "testMasterCreateTableRollback";
		LogSequence.deleteDirectory(new File(home));
		var master = new Master(home, new Config());
		var db = new MasterDatabase(master, "db1");
		try {
			var outIsNew = new OutObject<Boolean>();
			Assertions.assertNull(db.createTable("t1", outIsNew));
			Assertions.assertNull(db.getTable("t1"), "createTable 失败必须清理残留表条目");
		} finally {
			db.close();
			master.close();
			LogSequence.deleteDirectory(new File(home));
		}
	}

	private static BeginMigration newRequest() {
		var r = new BeginMigration();
		r.Argument.setDatabaseName("db1");
		r.Argument.setTableName("t1");
		r.Argument.setSourceBucketId(1L);
		r.Argument.setSourceEpoch(1L);
		r.Argument.setIsMove(false);
		r.Argument.setSplitKey(new Binary(new byte[]{5}));
		return r;
	}
}
