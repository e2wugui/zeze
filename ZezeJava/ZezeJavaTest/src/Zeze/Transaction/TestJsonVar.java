package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import com.alibaba.fastjson2.JSONObject;
import demo.App;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@NullMarked
public class TestJsonVar {
	@BeforeEach
	public void before() throws Exception {
		App.Instance.Start();
	}

	@Test
	public void testJsonObject() {
		var app = App.getInstance().getZeze();
		var table = requireNonNull(App.getInstance().demo_Module1).getTable1();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			table.getOrAdd(7678L).setJsonObject("{\"key\":\"old\"}");
			return Procedure.Success;
		}, "jsonObject.seed").call());
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			var view = requireNonNull(table.get(7678L)).getJsonObject_JSON_OBJECT();
			Assertions.assertEquals("old", view.put("key", "value"));
			return Procedure.Success;
		}, "jsonObject.put").call());
		Assertions.assertEquals(Procedure.LogicError, app.newProcedure(() -> {
			requireNonNull(table.get(7678L)).getJsonObject_JSON_OBJECT().clear();
			return Procedure.LogicError;
		}, "jsonObject.rollback").call());
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertEquals("{\"key\":\"value\"}", requireNonNull(table.get(7678L)).getJsonObject());
			table.remove(7678L);
			return Procedure.Success;
		}, "jsonObject.get").call());
	}

	@Test
	public void testJsonArray() {
		var app = App.getInstance().getZeze();
		var table = requireNonNull(App.getInstance().demo_Module1).getTable1();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			table.getOrAdd(7679L).setJsonArray("[1]");
			return Procedure.Success;
		}, "jsonArray.seed").call());
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			requireNonNull(table.get(7679L)).getJsonArray_JSON_ARRAY().clear();
			return Procedure.Success;
		}, "jsonArray.clear").call());
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			var json = new JSONObject();
			json.put("key", "value");
			requireNonNull(table.get(7679L)).getJsonArray_JSON_ARRAY().add(json);
			return Procedure.Success;
		}, "jsonArray.put").call());
		Assertions.assertEquals(Procedure.LogicError, app.newProcedure(() -> {
			requireNonNull(table.get(7679L)).getJsonArray_JSON_ARRAY().clear();
			return Procedure.LogicError;
		}, "jsonArray.rollback").call());
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertEquals("[{\"key\":\"value\"}]", requireNonNull(table.get(7679L)).getJsonArray());
			table.remove(7679L);
			return Procedure.Success;
		}, "jsonArray.get").call());
	}
}
