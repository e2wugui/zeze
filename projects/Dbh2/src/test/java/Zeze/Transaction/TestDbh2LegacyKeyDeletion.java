package Zeze.Transaction;

import java.util.List;
import java.util.Set;
import org.mockito.ArgumentCaptor;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import javax.xml.parsers.DocumentBuilderFactory;
import Zeze.Application;
import Zeze.Builtin.RedoQueue.BTaskId;
import Zeze.Config;
import Zeze.Dbh2.Dbh2Agent;
import Zeze.Dbh2.Dbh2AgentManager;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.Action2;
import Zeze.Util.FuncLong;
import Zeze.Util.KV;
import harness.Fast;
import harness.FastServerIds;
import harness.TableTemplate;
import org.junit.jupiter.api.Test;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Dbh2 存量超长键可以删除，读入口和新增写入继续执行各自的长度检查。 */
@Fast
public class TestDbh2LegacyKeyDeletion {
	private static final String TABLE = "TestDbh2LegacyKeyDeletion_records";

	@Test
	void legacyKeyReadFailsFastAndDeletePipelinePasses() throws Exception {
		Zeze.Dbh2.Dbh2TestSchemas.initialize();
		var manager = mock(Dbh2AgentManager.class);
		var master = mock(MasterAgent.class);
		var bucket = mock(Dbh2Agent.class);
		when(manager.openDatabase(anyString(), anyString())).thenReturn(master);
		doAnswer(invocation -> {
			Action2<Integer, Boolean> callback = invocation.getArgument(4);
			callback.run(0, true);
			return null;
		}).when(manager).createTableAsync(eq(master), anyString(), anyString(), anyString(), any());
		var meta = new Zeze.Builtin.Dbh2.BBucketMeta.Data();
		meta.setBucketId(1L);
		meta.setEpoch(1L);
		meta.setRaftConfig("bucket");
		when(manager.locateBucketMeta(eq(master), anyString(), anyString(), anyString(), any()))
				.thenReturn(meta);
		when(manager.openBucket("bucket")).thenReturn(bucket);

		var config = new Config();
		config.setServiceManager("disable");
		config.setServerId(FastServerIds.TEST_DBH2_LEGACY_KEY_DELETION);
		config.setDefaultTableConf(new Config.TableConf());
		config.setCheckpointPeriod(3_600_000);
		config.setCheckpointMode(CheckpointMode.Table);
		var defaultDb = new Config.DatabaseConf();
		defaultDb.setDatabaseUrl("dbh2_legacy_key_deletion");
		config.getDatabaseConfMap().put("", defaultDb);
		var tableConf = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
				.createElement("TableConf");
		tableConf.setAttribute("Name", TABLE);
		tableConf.setAttribute("DatabaseName", "dbh2");
		new Config.TableConf(config, tableConf);
		var app = new Application("TestDbh2LegacyKeyDeletion", config);
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("dbh2://127.0.0.1:1/legacyKeys");
		dbConf.setDisableOperates(true);
		app.getDatabases().put("dbh2", new Zeze.Dbh2.Database(app, manager, dbConf));
		try {
			app.start();
			var table = new TableDynamic<>(app, TABLE,
					new TableTemplate<>(TABLE, Binary.class, BTaskId.class, ByteBuffer::Wrap, Binary::new, BTaskId::new));
			var checkpoint = requireNonNull(app.getCheckpoint());

			var legacy = new Binary("x".repeat(Database.eMaxKeyLength + 1));
			var stored = new BTaskId();
			stored.setTaskId(10);
			when(bucket.get("legacyKeys", TABLE, legacy, 1L, 1L))
					.thenReturn(new Dbh2Agent.GetResult(Dbh2Agent.GetStatus.OK, ByteBuffer.encode(stored)));

			// 存量超长键读入口快速失败。
			var readFailure = assertThrows(IllegalArgumentException.class, () -> table.selectDirty(legacy));
			assertTrue(readFailure.getMessage().contains(TABLE), readFailure.getMessage());
			assertTrue(readFailure.getMessage().contains(String.valueOf(Database.eMaxKeyLength + 1)),
					readFailure.getMessage());
			verify(bucket, never()).get("legacyKeys", TABLE, legacy, 1L, 1L);

			// 删除管线全程零检查：load 旧值→ tombstone。
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				table.remove(legacy);
				return 0L;
			}, "TestDbh2LegacyKeyDeletion.remove").call());

			verify(bucket).get("legacyKeys", TABLE, legacy, 1L, 1L);

			// flush 删除存量超长键。
			var record = requireNonNull(requireNonNull(table.getCache()).get(legacy));
			assertTrue(record.getDirty());
			checkpoint.flush(List.of(record));
			var commits = ArgumentCaptor.forClass(BPrepareBatches.Data.class);
			verify(manager).commit(commits.capture());
			var batches = commits.getValue().getDatas();
			assertEquals(Set.of("bucket"), batches.keySet());
			var batch = requireNonNull(batches.get("bucket")).getBatch();
			assertEquals(Set.of(legacy), batch.getDeletes());
			assertTrue(batch.getPuts().isEmpty());
			assertFalse(record.getDirty());

			// 兜底断言：手工绕过 typed 入口的超长脏记录在 flush 的后端 replace 处被拒，保持 dirty。
			clearInvocations(manager);
			var tooLong = new Binary(new byte[Database.eMaxKeyLength + 1]);
			var rejectedRecord = dirtyRecord(table, tooLong);
			var failure = assertThrows(RuntimeException.class,
					() -> checkpoint.flush(List.of(rejectedRecord)));
			assertInstanceOf(IllegalArgumentException.class, failure.getCause());
			assertTrue(rejectedRecord.getDirty());
			verify(manager, never()).commit(any());

			var maxKey = new Binary(new byte[Database.eMaxKeyLength]);
			var acceptedRecord = dirtyRecord(table, maxKey);
			checkpoint.flush(List.of(acceptedRecord));
			verify(manager).commit(any());
			assertFalse(acceptedRecord.getDirty());
		} finally {
			app.stop();
		}
	}

	private static Record1<Binary, BTaskId> dirtyRecord(TableX<Binary, BTaskId> table, Binary key) {
		var value = new BTaskId();
		value.setTaskId(20);
		var record = new Record1<>(table, key, value);
		record.setDirty(true);
		return record;
	}
}
