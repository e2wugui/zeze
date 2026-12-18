package Zeze.Transaction;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import Zeze.Application;
import Zeze.Builtin.Collections.Queue.BQueue;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.Key;
import demo.Module1.Table1;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Test;

@Fast
public class TestGeneratedBeanCopy {
	@Test
	public void preservesUnknownFields() {
		var input = ByteBuffer.Allocate();
		input.WriteTag(0, 99, ByteBuffer.INTEGER);
		input.WriteLong(123);
		input.WriteByte(0);
		var source = new BQueue();
		source.decode(input);
		var unknown = requireNonNull(source.unknown());
		var copy = source.copy();
		source.clearUnknown();
		assertArrayEquals(unknown, copy.unknown());
	}

	private static BSimple simple(int value) {
		var bean = new BSimple();
		bean.setInt_1(value);
		return bean;
	}

	@Test
	public void bindsReadOnlyViewsAndMapKeysToCopiedValues() {
		var source = new BValue();
		var item = new demo.Module2.BValue();
		item.setS(7);
		source.getMap11().put(9L, item);
		var copy = source.copy();
		var copied = requireNonNull(copy.getMap11().get(9L));
		assertNotSame(item, copied);
		assertEquals(9L, copied.mapKey());
		copied.setS(8);
		assertEquals(8, requireNonNull(copy.getMap11ReadOnly().get(9L)).getS());
		assertEquals(7, requireNonNull(source.getMap11ReadOnly().get(9L)).getS());
	}

	@Test
	public void copiesNestedFieldsAndRemapsDynamicValuesLikeAssign() {
		var source = new BValue();
		source.setBean12(simple(11));
		source.setDynamic14(simple(22));
		source.setKey28(new Key((short)3, "key"));
		// 模拟已解码的别名。直接复制包装器保留 ID，字段赋值重新映射。
		DynamicBean field = source.getDynamic14();
		field.typeId = 123456;
		field.mapKey(42);
		var direct = source.getDynamic14().copy();
		assertEquals(123456, direct.getTypeId());
		assertNull(direct.mapKey());
		assertNotSame(field.getBean(), direct.getBean());
		assertEquals(field.variableId(), direct.variableId());

		var copy = source.copy();
		assertEquals(BValue.DynamicTypeId_Dynamic14_demo_Module1_BSimple, copy.getDynamic14().getTypeId());
		assertEquals(source.getKey28(), copy.getKey28());
		assertNotSame(source.getBean12().getRemoved(), copy.getBean12().getRemoved());
		assertNotEquals(source.getBean12().objectId(), copy.getBean12().objectId());
		assertTrue(copy.getDynamic23().isEmpty());
		assertNotSame(source.getDynamic23().getBean(), copy.getDynamic23().getBean());
		assertNotSame(source.getDynamic23().getBean(), source.getDynamic23().copy().getBean());
		assertNull(copy.getDynamic14().mapKey());
		copy.getBean12().setInt_1(33);
		((BSimple)copy.getDynamic14().getBean()).setInt_1(44);
		assertEquals(11, source.getBean12().getInt_1());
		assertEquals(22, ((BSimple)field.getBean()).getInt_1());
	}

	@Test
	public void copiesTransactionViewAndCanAttachAfterRollback() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setServerId(FastServerIds.TEST_GENERATED_BEAN_COPY);
		config.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("generated_bean_copy_" + config.getServerId());
		config.getDatabaseConfMap().put("", db);
		var app = new Application("TestGeneratedBeanCopy", config);
		var table = new Table1();
		app.setSchemas(new demo.Schemas());
		app.addTable(requireNonNull(config.getTableConf("demo_Module1_Table1")).getDatabaseName(), table);
		app.start();
		try {
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(1L).setInt_1(1);
				return Procedure.Success;
			}, "copy.prepare").call());
			var snapshot = new java.util.concurrent.atomic.AtomicReference<BValue>();
			assertEquals(Procedure.LogicError, app.newProcedure(() -> {
				var source = table.getOrAdd(1L);
				source.setInt_1(2);
				source.setBean12(simple(3));
				source.setDynamic14(simple(4));
				snapshot.set(source.copy());
				return Procedure.LogicError;
			}, "copy.rollback").call());
			var copy = requireNonNull(snapshot.get());
			assertFalse(copy.isManaged());
			assertFalse(copy.getBean12().isManaged());
			assertNull(copy.getDynamic14().getBean().parent());
			assertEquals(2, copy.getInt_1());
			assertEquals(3, copy.getBean12().getInt_1());
			assertEquals(4, ((BSimple)copy.getDynamic14().getBean()).getInt_1());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.insert(2L, copy);
				copy.setBean12(simple(5));
				copy.setDynamic14(simple(6));
				return Procedure.Success;
			}, "copy.attach").call());
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var original = table.getOrAdd(1L);
				assertEquals(1, original.getInt_1());
				assertTrue(original.getDynamic14().isEmpty());
				var attached = table.getOrAdd(2L);
				assertEquals(5, attached.getBean12().getInt_1());
				assertEquals(6, ((BSimple)attached.getDynamic14().getBean()).getInt_1());
				return Procedure.Success;
			}, "copy.verify").call());
		} finally {
			app.stop();
		}
	}
}
