package Zeze.Transaction;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import Zeze.Application;
import Zeze.Builtin.Collections.Queue.BQueue;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Helper;
import Zeze.Transaction.Collections.CollOne;
import Zeze.Transaction.Collections.PMap2;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.Key;
import demo.Module1.Table1;
import demo.Module1.ValuePayload;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Test;

@Fast
public class TestGeneratedBeanCopy {
	@Test
	public void fieldIdsAreFixedBeforeAttachmentAndSurviveCopy() throws ReflectiveOperationException {
		assertThrows(NoSuchFieldException.class, () -> Bean.class.getDeclaredField("variableId"));
		assertThrows(NoSuchMethodException.class, () -> Bean.class.getMethod("variableId"));
		assertThrows(NoSuchMethodException.class, () -> Bean.class.getMethod("variableId", int.class));
		var original = new BValue();
		for (var value : new BValue[]{original, original.copy()}) {
			assertEquals(Table1.VAR_list9, value.getList9().variableId());
			assertEquals(Table1.VAR_set10, value.getSet10().variableId());
			assertEquals(Table1.VAR_map11, value.getMap11().variableId());
			assertEquals(Table1.VAR_dynamic14, value.getDynamic14().variableId());
			assertEquals(Table1.VAR_map15, value.getMap15().variableId());
			assertEquals(Table1.VAR_list30, value.getList30().variableId());
			assertEquals(Table1.VAR_sortedmap1, value.getSortedmap1().variableId());
			assertEquals(Table1.VAR_sortedmap2, value.getSortedmap2().variableId());
			Map2TestSupport.attach(value);
			var field = assertInstanceOf(CollOne.class, value.getBean12().parent());
			assertEquals(Table1.VAR_bean12, field.variableId());
		}
	}

	@Test
	public void collectionIdsStayWithinTheObjectLogKeyRange() {
		assertThrows(IllegalArgumentException.class, () -> new CollOne<>(-1, new BSimple(), BSimple::new));
		assertThrows(IllegalArgumentException.class,
				() -> new CollOne<>(Bean.MAX_VARIABLE_ID + 1, new BSimple(), BSimple::new));
		assertEquals(Bean.MAX_VARIABLE_ID,
				new CollOne<>(Bean.MAX_VARIABLE_ID, new BSimple(), BSimple::new).variableId());
	}

	@Test
	public void tableFieldAndRowMapHaveIndependentIds() {
		var value = new demo.ModuleGTable.BValue();
		var outer1 = value.getGTable2().getPMap2();
		var outer2 = value.getGTable3().getPMap2();
		assertEquals(2, outer1.variableId());
		assertEquals(3, outer2.variableId());
		assertEquals(1, outer1.getOrAdd(1).getPMap1().variableId());
		assertEquals(1, outer2.getOrAdd(1).getPMap2().variableId());
	}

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
		var field = source.getDynamic14();
		new PMap2<>(Integer.class, ValuePayload.class).put(42, field);
		assertEquals(42, field.mapKey());
		var direct = source.getDynamic14().copy();
		assertEquals(2L, direct.getTypeId());
		assertNull(direct.mapKey());
		assertNotSame(field.getBean(), direct.getBean());
		assertEquals(field.variableId(), direct.variableId());

		var copy = source.copy();
		assertEquals(ValuePayload.TYPEID_demo_Module1_BSimple, copy.getDynamic14().getTypeId());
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
			verifyRollbackCopyAndReattach(app, table);
			verifyDynamicSavepointsAndCheckpoint(app, table);
		} finally {
			app.stop();
		}
	}

	private static void verifyRollbackCopyAndReattach(Application app, Table1 table) throws Exception {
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
	}

	private static void verifyDynamicSavepointsAndCheckpoint(Application app, Table1 table) throws Exception {
		var attempts = new java.util.concurrent.atomic.AtomicInteger();
		assertEquals(Procedure.Success, app.newProcedure(() -> {
			var row = table.getOrAdd(3L);
			var field = row.getDynamic14();
			assertTrue(field.isEmpty());
			row.setDynamic14(new demo.Bean1(17));
			assertEquals(1, field.getTypeId());
			if (attempts.incrementAndGet() == 1)
				requireNonNull(Transaction.getCurrent()).throwRedo(table.getId(), "retry dynamic replacement");
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				row.setDynamic14(simple(100));
				assertEquals(2, field.typeId());
				assertEquals(Procedure.LogicError, app.newProcedure(() -> {
					field.reset();
					assertTrue(field.isEmpty());
					return Procedure.LogicError;
				}, "dynamic.rollback").call());
				assertEquals(2, field.getTypeId());
				assertEquals(Helper.encodeJson(field.copy()), Helper.encodeJson(field));
				return Procedure.Success;
			}, "dynamic.merge").call());
			assertEquals(2, field.getTypeId());
			assertEquals(100, ((BSimple)field.getBean()).getInt_1());
			return Procedure.Success;
		}, "dynamic.retry").call());
		assertTrue(attempts.get() >= 2);
		app.checkpointRun();
		var before = requireNonNull(table.selectFromDatabase(3L));
		assertEquals(Procedure.Success, app.newProcedure(() -> {
			table.getOrAdd(3L).setInt_1(11);
			return Procedure.Success;
		}, "dynamic.unrelated").call());
		app.checkpointRun();
		var after = requireNonNull(table.selectFromDatabase(3L));
		assertEquals(11, after.getInt_1());
		for (var row : new BValue[]{before, after}) {
			var bytes = ByteBuffer.Allocate();
			row.getDynamic14().encode(bytes);
			assertArrayEquals(new byte[]{2, 16, 64, 100, 0}, bytes.Copy());
		}
	}
}
