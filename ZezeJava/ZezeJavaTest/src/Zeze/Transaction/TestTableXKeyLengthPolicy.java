package Zeze.Transaction;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import Zeze.Application;
import Zeze.Builtin.Collections.DepartmentTree.tDepartment;
import Zeze.Builtin.RedoQueue.BTaskId;
import Zeze.Builtin.Timer.BAccountClientId;
import Zeze.Builtin.Timer.tAccountOfflineTimers;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.FuncLong;
import Zeze.Util.RocksDatabase;
import harness.Fast;
import harness.FastServerIds;
import harness.TableTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 超长键契约（Database.eMaxKeyLength 注释）在裸 RocksDb 后端的钉子：
 * 写入口（put/tryAdd/getOrAdd）与读冷路径在事务成功之前拒绝 >900；
 * remove 管线（含 Immediately 同步 flush 的 tombstone）零检查；
 * remove 后同事务写回仍被写入口顶部拦截；walk 放行；等长 900 全流程正常。
 * 入口在修改发生前抛出——捕获后事务仍可正常提交收尾（无残留副作用）。
 */
@Fast
public class TestTableXKeyLengthPolicy {
	private static final String TABLE = "TestTableXKeyLengthPolicy_records";

	@TempDir
	Path tempDir;

	@Test
	void typedEntriesEnforceBudgetWhileRemoveAndWalkExempt() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setServerId(FastServerIds.TEST_TABLEX_KEY_LENGTH_POLICY);
		config.setDefaultTableConf(new Config.TableConf());
		config.setCheckpointMode(CheckpointMode.Immediately); // 提交即落库：remove 的 tombstone 走真实无检查管线
		var defaultDb = new Config.DatabaseConf();
		defaultDb.setDatabaseType(Config.DbType.RocksDb);
		defaultDb.setDatabaseUrl(tempDir.resolve("dbhome").toString());
		config.getDatabaseConfMap().put("", defaultDb);
		// 通过旧库列族预置超长记录，绕过新写入口的 900 字节限制。
		try (var db = new RocksDatabase(defaultDb.getDatabaseUrl())) {
			var legacy = new BTaskId();
			legacy.setTaskId(19);
			db.getOrAddTable(TABLE).put(new byte[Database.eMaxKeyLength + 1], ByteBuffer.encode(legacy).Copy());
		}
		var app = new Application("TestTableXKeyLengthPolicy", config);
		try {
			app.start();
			var table = new TableDynamic<>(app, TABLE,
					new TableTemplate<>(TABLE, Binary.class, BTaskId.class, ByteBuffer::Wrap, Binary::new, BTaskId::new));

			var tooLong = new Binary(new byte[Database.eMaxKeyLength + 1]);
			var maxKey = new Binary(new byte[Database.eMaxKeyLength]);

			// 写入口封死：put/tryAdd/getOrAdd 在任何修改之前拒绝，事务可正常收尾。
			var rejected = new IllegalArgumentException[3];
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				var v = new BTaskId();
				try {
					table.put(tooLong, v);
				} catch (IllegalArgumentException e) {
					rejected[0] = e;
				}
				try {
					table.tryAdd(tooLong, v);
				} catch (IllegalArgumentException e) {
					rejected[1] = e;
				}
				try {
					table.getOrAdd(tooLong);
				} catch (IllegalArgumentException e) {
					rejected[2] = e;
				}
				return 0L;
			}, "TestTableXKeyLengthPolicy.write").call());
			for (int i = 0; i < rejected.length; i++) {
				assertNotNull(rejected[i], "entry " + i + " should reject");
				assertTrue(rejected[i].getMessage().contains(TABLE), rejected[i].getMessage());
			}

			// 读冷路径快速失败：检查先于装载，即使键存在仍拒绝。
			var readRejected = new IllegalArgumentException[1];
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				try {
					table.get(tooLong);
				} catch (IllegalArgumentException e) {
					readRejected[0] = e;
				}
				return 0L;
			}, "TestTableXKeyLengthPolicy.read").call());
			assertNotNull(readRejected[0]);

			// 等长 900 全流程：写→读→Immediately 落库→select 族直查。
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				var v = new BTaskId();
				v.setTaskId(7);
				table.put(maxKey, v);
				assertEquals(7L, requireNonNull(table.get(maxKey)).getTaskId());
				return 0L;
			}, "TestTableXKeyLengthPolicy.put").call());
			assertEquals(7L, requireNonNull(table.selectFromDatabase(maxKey)).getTaskId());
			assertEquals(7L, requireNonNull(table.selectDirty(maxKey)).getTaskId());

			// walk 放行：等长 900 键与存量 901 键均应可读。
			var walked = new ArrayList<Binary>();
			table.walk((k, v) -> {
				walked.add(k);
				assertEquals(k.equals(maxKey) ? 7L : 19L, v.getTaskId());
				return true;
			});
			assertEquals(List.of(maxKey, tooLong), walked);

			// 删除豁免：remove 存量超长键，Immediately 同步 flush tombstone 无检查。
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				table.remove(tooLong);
				return 0L;
			}, "TestTableXKeyLengthPolicy.remove").call());
			walked.clear();
			table.walkDatabase((k, v) -> {
				walked.add(k);
				return true;
			});
			assertEquals(List.of(maxKey), walked);

			// remove 后同事务写回仍被拦：写入口顶部执法不信任热路径。
			var reWrite = new IllegalArgumentException[1];
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				table.remove(tooLong);
				try {
					table.put(tooLong, new BTaskId());
				} catch (IllegalArgumentException e) {
					reWrite[0] = e;
				}
				return 0L;
			}, "TestTableXKeyLengthPolicy.rewrite").call());
			assertNotNull(reWrite[0]);

			// tryAdd(null, v) 在事务内应抛 IllegalArgumentException("key is null") 而非 NPE。
			var nullKeyRejected = new IllegalArgumentException[1];
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				try {
					//noinspection DataFlowIssue
					table.tryAdd(null, new BTaskId());
				} catch (IllegalArgumentException e) {
					nullKeyRejected[0] = e;
				}
				return 0L;
			}, "TestTableXKeyLengthPolicy.tryAddNullKey").call());
			assertNotNull(nullKeyRejected[0]);
			assertEquals("key is null", nullKeyRejected[0].getMessage());

			// 模板构造的 TableDynamic 委托模板 checkKeyLength 时，异常消息须显示动态表名。
			var tplTable = new tAccountOfflineTimers();
			var dynName = "TestTableXKeyLengthPolicy_dyn_acct";
			var dynTable = new TableDynamic<>(app, dynName, tplTable);
			var raw = ByteBuffer.Allocate();
			raw.WriteTag(0, 1, ByteBuffer.BYTES);
			raw.WriteString("a".repeat(450));
			raw.WriteTag(1, 2, ByteBuffer.BYTES);
			raw.WriteString("b".repeat(450));
			raw.WriteByte(0);
			var expectedSize = raw.size();
			var overlongKey = BAccountClientId.readFrom(raw);
			var dynRejected = new IllegalArgumentException[1];
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				try {
					dynTable.get(overlongKey);
				} catch (IllegalArgumentException e) {
					dynRejected[0] = e;
				}
				return 0L;
			}, "TestTableXKeyLengthPolicy.dynTemplate").call());
			assertNotNull(dynRejected[0]);
			var dynMsg = dynRejected[0].getMessage();
			assertTrue(dynMsg.contains(dynName), dynMsg);
			assertFalse(dynMsg.contains(tplTable.getName()), dynMsg);
			assertTrue(dynMsg.contains(String.valueOf(expectedSize)), dynMsg);

			// String 模板 TableDynamic 应直接继承 KEY_CHECK_STRING 模式，且超长报错显示动态表名。
			var strTpl = new tDepartment();
			var dynStrName = "TestTableXKeyLengthPolicy_dyn_dept";
			var dynStrTable = new TableDynamic<>(app, dynStrName, strTpl);
			assertEquals(TableX.KEY_CHECK_STRING, dynStrTable.getKeyCheckMode());
			var dynStrRejected = new IllegalArgumentException[1];
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				try {
					dynStrTable.get("a".repeat(899));
				} catch (IllegalArgumentException e) {
					dynStrRejected[0] = e;
				}
				return 0L;
			}, "TestTableXKeyLengthPolicy.dynStrTemplate").call());
			assertNotNull(dynStrRejected[0]);
			var dynStrMsg = dynStrRejected[0].getMessage();
			assertTrue(dynStrMsg.contains(dynStrName), dynStrMsg);
			assertFalse(dynStrMsg.contains(strTpl.getName()), dynStrMsg);
			assertTrue(dynStrMsg.contains("901"), dynStrMsg);

			// selectFromDatabase(null) 应抛 IllegalArgumentException("key is null")。
			//noinspection DataFlowIssue
			var selectNullEx = assertThrows(IllegalArgumentException.class, () -> table.selectFromDatabase(null));
			assertEquals("key is null", selectNullEx.getMessage());

			// 同事务 remove 后再 tryAdd：合法键成功写入，超长键仍被拦截。
			var reTryAdd = new IllegalArgumentException[1];
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				table.remove(tooLong);
				try {
					table.tryAdd(tooLong, new BTaskId());
				} catch (IllegalArgumentException e) {
					reTryAdd[0] = e;
				}
				table.remove(maxKey);
				var reAdded = new BTaskId();
				reAdded.setTaskId(99);
				assertTrue(table.tryAdd(maxKey, reAdded));
				assertFalse(table.tryAdd(maxKey, new BTaskId()));
				assertEquals(99L, requireNonNull(table.get(maxKey)).getTaskId());
				return 0L;
			}, "TestTableXKeyLengthPolicy.removeThenTryAdd").call());
			assertNotNull(reTryAdd[0]);
			assertEquals(99L, requireNonNull(table.selectFromDatabase(maxKey)).getTaskId());

			// 删除 900 键收尾全流程。
			assertEquals(0L, app.newProcedure((FuncLong)() -> {
				table.remove(maxKey);
				return 0L;
			}, "TestTableXKeyLengthPolicy.cleanup").call());
			assertNull(table.selectFromDatabase(maxKey));
		} finally {
			app.stop();
		}
	}
}
