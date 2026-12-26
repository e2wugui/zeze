package Zeze.Transaction;

import java.util.concurrent.atomic.AtomicReference;

import Zeze.Serialize.ByteBuffer;
import demo.Module1.BValue;
import demo.Module1.tflush;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestJsonSavepoint {
	private static void checkValues(BValue bean, int n) {
		assertEquals("{\"items\":[" + n + "]}", bean.getJsonObject());
		assertEquals("[{\"n\":" + n + "}]", bean.getJsonArray());
	}

	private static void edit(BValue bean, int n) {
		var object = bean.getJsonObject_JSON_OBJECT();
		var array = bean.getJsonArray_JSON_ARRAY();
		assertSame(object, bean.getJsonObject_JSON_OBJECT());
		assertSame(array, bean.getJsonArray_JSON_ARRAY());
		object.getJSONArray("items").set(0, n);
		array.getJSONObject(0).put("n", n);
		checkValues(bean, n);
	}

	@Test
	public void writableJsonRejectsTopLevelNullBeforeReplacingLog() throws Exception {
		var app = Map2TestSupport.newApp("jsonNull");
		try {
			var table = (tflush)requireNonNull(app.getTable("demo_Module1_tflush"));
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var bean = table.getOrAdd(1L);
				bean.setJsonObject("");
				bean.setJsonArray("");
				assertTrue(bean.getJsonObject_JSON_OBJECT().isEmpty());
				assertTrue(bean.getJsonArray_JSON_ARRAY().isEmpty());
				assertEquals(Procedure.LogicError, app.newProcedure(() -> {
					bean.setJsonObject("null");
					bean.setJsonArray("null");
					assertAll(
							() -> assertThrows(IllegalArgumentException.class, bean::getJsonObject_JSON_OBJECT),
							() -> assertThrows(IllegalArgumentException.class, bean::getJsonArray_JSON_ARRAY));
					assertEquals("null", bean.getJsonObject());
					assertEquals("null", bean.getJsonArray());
					return Procedure.LogicError;
				}, "json.rejectNull").call());
				assertEquals("{}", bean.getJsonObject());
				assertEquals("[]", bean.getJsonArray());
				return Procedure.Success;
			}, "json.rollback").call());
		} finally {
			app.stop();
		}
	}

	@Test
	public void nestedJsonEditsAreIsolatedAndReplayOnlyCommittedValues() throws Exception {
		var app = Map2TestSupport.newApp("jsonSavepoint");
		try {
			var table = (tflush)requireNonNull(app.getTable("demo_Module1_tflush"));
			var delta = new AtomicReference<byte[]>();
			table.getChangeListenerMap().addListener((key, record) -> {
				if (record.getState() == Changes.Record.Edit) {
					var bb = ByteBuffer.Allocate();
					record.encode(bb);
					delta.set(bb.Copy());
				}
			});
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(1L);
				return Procedure.Success;
			}, "json.seed").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var bean = requireNonNull(table.get(1L));
				bean.setJsonObject("{\"items\":[0]}");
				bean.setJsonArray("[{\"n\":0}]");
				edit(bean, 1);
				// 文本往返会丢失显式 null 键，并可能把 Long 重新解析成 Integer。
				bean.getJsonObject_JSON_OBJECT().put("optional", null);
				bean.getJsonArray_JSON_ARRAY().getJSONObject(0).put("n", 1L);
				var txn = requireNonNull(Transaction.getCurrent());
				long key = bean.objectId() + tflush.VAR_jsonObject;
				var parent = requireNonNull(txn.getLog(key));
				assertFalse(txn.isLogSharedWithParent(parent));
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					checkValues(bean, 1);
					assertSame(parent, txn.getLog(key));
					return Procedure.Success;
				}, "json.readText").call());
				assertSame(parent, txn.getLog(key));
				assertEquals(Procedure.LogicError, app.newProcedure(() -> {
					assertTrue(txn.isLogSharedWithParent(parent));
					assertTrue(bean.getJsonObject_JSON_OBJECT().containsKey("optional"));
					assertEquals(1L, bean.getJsonArray_JSON_ARRAY().getJSONObject(0).get("n"));
					edit(bean, 2);
					assertNotSame(parent, txn.getLog(key));
					assertEquals(Procedure.Success, app.newProcedure(() -> {
						edit(bean, 3);
						return Procedure.Success;
					}, "json.innerCommit").call());
					checkValues(bean, 3);
					return Procedure.LogicError;
				}, "json.outerRollback").call());
				assertSame(parent, txn.getLog(key));
				checkValues(bean, 1);
				assertEquals(Procedure.Success, app.newProcedure(() -> {
					edit(bean, 4);
					assertEquals(Procedure.LogicError, app.newProcedure(() -> {
						edit(bean, 5);
						bean.setJsonArray("[]");
						return Procedure.LogicError;
					}, "json.innerRollback").call());
					checkValues(bean, 4);
					return Procedure.Success;
				}, "json.outerCommit").call());
				checkValues(bean, 4);
				return Procedure.Success;
			}, "json.edit").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				checkValues(requireNonNull(table.get(1L)), 4);
				return Procedure.Success;
			}, "json.committed").call());
			var bb = ByteBuffer.Wrap(requireNonNull(delta.get()));
			checkValues(requireNonNull(table.applyChange(new BValue(), bb)), 4);
			assertTrue(bb.isEmpty());
		} finally {
			app.stop();
		}
	}
}
