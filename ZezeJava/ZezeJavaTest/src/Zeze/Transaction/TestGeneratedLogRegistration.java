package Zeze.Transaction;

import java.util.List;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.CollOne;
import Zeze.Transaction.Collections.List2Meta;
import Zeze.Transaction.Collections.LogMap1;
import Zeze.Transaction.Collections.LogOne;
import Zeze.Transaction.Collections.LogOneMeta;
import Zeze.Transaction.Collections.Map1Meta;
import Zeze.Transaction.Collections.SortedMap2Meta;
import Zeze.Transaction.GTable.GTable1;
import Zeze.Transaction.GTable.GTable2;
import demo.Module1.BItem;
import demo.Module1.BValue;
import dynamicred.Demo.Order;
import dynamicred.Demo.Quantity;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestGeneratedLogRegistration {
	public static final class Schema extends Order {
		public Schema() {
			throw new AssertionError("registration must not instantiate a generated bean");
		}

		public static void registerLogs(LogRegistration batch) {
			if (!batch.enter(Schema.class))
				return;
			Order.registerLogs(batch);
			batch.register(Map1Meta.get(String.class, Integer.class));
			registerLogs(batch);
		}
	}

	@Test
	public void classAndMethodReferenceShareSchema() {
		LogRegistry.register(Schema::registerLogs);
		LogRegistry.register(batch -> batch.includeBean(Schema.class));
		var input = ByteBuffer.Allocate();
		input.WriteUInt(0);
		input.WriteUInt(0);
		var id = Map1Meta.get(String.class, Integer.class).logTypeId;
		assertInstanceOf(LogMap1.class, LogRegistry.decode(id, 1, input));
		assertTrue(input.isEmpty());
	}

	@Test
	public void generatedTableIncludesDynamicOnlyDependency() {
		var batch = new LogRegistration();
		new demo.Module1.tflush().registerLogs(batch);
		assertTrue(batch.factories.containsKey(LogOneMeta.get(BItem.class).logTypeId));
		assertTrue(batch.dynamicFields.containsKey(new DynamicField.Id(BValue.TYPEID, 14)));
		assertTrue(batch.dynamicFields.containsKey(new DynamicField.Id(BItem.TYPEID, 14)));
	}

	private abstract static class Fields extends Bean {
	}

	private abstract static class OtherFields extends Bean {
	}

	@Test
	public void emptyBeanTableSharesRegistrationWithGeneratedTables() throws Exception {
		var app = Map2TestSupport.newApp("EmptyBeanTable");
		try {
			new TableDynamic<Long, EmptyBean>(app, "empty_bean_keys", key -> {
				var bb = ByteBuffer.Allocate();
				bb.WriteLong(key);
				return bb;
			}, ByteBuffer::ReadLong, EmptyBean::new, false, null, Long.class, EmptyBean.class);
			LogRegistry.registerTables(app);
			assertReplaysReplacement(EmptyBean.class, new EmptyBean());
			assertReplaysReplacement(BValue.class, new BValue());
		} finally {
			app.stop();
		}
	}

	private static <V extends Bean> void assertReplaysReplacement(Class<V> type, V value) {
		var meta = LogOneMeta.get(type);
		var target = new CollOne<>(value, meta);
		var input = ByteBuffer.Allocate();
		new LogOne<>(new EmptyBean(), 1, target, value).encode(input);
		target.followerApply(LogRegistry.decode(meta.logTypeId, 1, input));
		assertTrue(input.isEmpty());
		assertNotSame(value, target.getValue());
		assertEquals(type, target.getValue().getClass());
	}

	@Test
	public void duplicateFieldIdIsRejectedBeforeRegistration() {
		var ownerId = Bean.hash64(Fields.class.getName());
		DynamicField.declare(Fields.class, ownerId, 6, b -> 1, id -> null);
		assertThrows(IllegalStateException.class,
				() -> DynamicField.declare(Fields.class, ownerId, 6, b -> 2, id -> null));
	}

	@Test
	public void conflictingFieldDoesNotPublishTheRestOfTheBatch() {
		var ownerId = Bean.hash64(OtherFields.class.getName());
		var first = DynamicField.declare(Fields.class, ownerId, 4, b -> 1, id -> null);
		var conflict = DynamicField.declare(OtherFields.class, ownerId, 4, b -> 2, id -> null);
		var fresh = DynamicField.declare(OtherFields.class, ownerId, 5, b -> 1, id -> null);
		assertThrows(IllegalStateException.class, () -> LogRegistry.register(r -> {
			r.register(first);
			r.register(conflict);
		}));
		assertThrows(IllegalStateException.class, () -> LogRegistry.requireDynamicField(first.id));
		LogRegistry.register(r -> {
			r.register(first);
			r.register(first);
		});
		LogRegistry.register(r -> r.register(first));
		assertThrows(IllegalStateException.class, () -> LogRegistry.register(r -> {
			r.register(fresh);
			r.register(conflict);
		}));
		assertSame(first, LogRegistry.requireDynamicField(first.id));
		assertThrows(IllegalStateException.class, () -> LogRegistry.requireDynamicField(fresh.id));
		assertDoesNotThrow(() -> List2Meta.createDynamic(conflict));
		assertDoesNotThrow(() -> List2Meta.createDynamic(fresh));
	}

	@Test
	public void primitiveAndBoxedSchemasShareLogIdentity() {
		var primitive = GTable1.getFactory(long.class, String.class, Integer.class);
		var boxed = GTable1.getFactory(Long.class, String.class, Integer.class);
		var batch = new LogRegistration();
		batch.register(primitive.getPmapMeta());
		batch.register(boxed.getPmapMeta());
		batch.register(Map1Meta.get(int.class, long.class));
		batch.register(Map1Meta.get(Integer.class, Long.class));
		assertEquals(2, batch.factories.size());
	}

	public static final class InheritedOrder extends Order {
		public InheritedOrder() {
			throw new AssertionError("registration must not instantiate a subclass of a generated bean");
		}
	}

	private abstract static class MissingSchemaBean extends Bean {
	}

	public static final class MissingEnter extends EmptyBean {
		public static void registerLogs(LogRegistration batch) {
			EmptyBean.registerLogs(batch);
		}
	}

	public abstract static class WrongReturnType extends Bean {
		public static boolean registerLogs(LogRegistration batch) {
			throw new AssertionError("invalid registration method must not run");
		}
	}

	@Test
	public void includeBeanRequiresVoidMethodAndDeclaringClassEntry() {
		assertThrows(IllegalStateException.class, () -> LogRegistry.register(r -> r.includeBean(MissingEnter.class)));
		assertThrows(IllegalStateException.class, () -> LogRegistry.register(r -> r.includeBean(WrongReturnType.class)));
	}

	@Test
	public void subclassInheritsGeneratedSchemaAndMissingSchemaFailsFast() {
		var batch = new LogRegistration();
		batch.includeBean(InheritedOrder.class);
		assertTrue(batch.factories.containsKey(LogOneMeta.get(Order.class).logTypeId));
		assertTrue(batch.factories.containsKey(LogOneMeta.get(InheritedOrder.class).logTypeId));
		assertThrows(IllegalStateException.class, () -> LogRegistry.register(r -> r.includeBean(MissingSchemaBean.class)));
	}

	public static final class DeclaredOrder extends Order {
	}

	@Test
	public void collOneReplaysItsDeclaredSubclassWithInheritedSchema() {
		LogRegistry.register(r -> List.of(Order.class, DeclaredOrder.class).forEach(r::includeBean));
		var meta = LogOneMeta.get(DeclaredOrder.class);
		var value = new DeclaredOrder();
		value.getDirectQuantity().setBean(new Quantity(42));
		var log = new LogOne<>(new EmptyBean(), 1, new CollOne<>(value, meta), value);
		var input = ByteBuffer.Allocate();
		log.encode(input);
		var target = new CollOne<>(new DeclaredOrder(), meta);
		target.followerApply(LogRegistry.decode(log.getTypeId(), 1, input));
		assertTrue(input.isEmpty());
		assertEquals(DeclaredOrder.class, target.getValue().getClass());
		assertEquals(42, assertInstanceOf(Quantity.class, target.getValue().getDirectQuantity().getBean()).getQuantity());
	}

	@Test
	public void failedCollectionLeavesFieldsUnpublishedAndBindable() {
		var type = Bean.hash64(Fields.class.getName());
		var gridField = DynamicField.declare(Fields.class, type, 1, b -> 1, id -> null);
		assertThrows(IllegalStateException.class, () -> LogRegistry.register(batch -> {
			batch.register(gridField);
			throw new IllegalStateException("invalid dependency");
		}));
		assertThrows(IllegalStateException.class, () -> LogRegistry.requireDynamicField(gridField.id));
		var grid = GTable2.getFactory(Long.class, Integer.class, gridField);
		var list = List2Meta.createDynamic(DynamicField.declare(Fields.class, type, 2, b -> 1, id -> null));
		var sorted = SortedMap2Meta.createDynamic(Integer.class,
				DynamicField.declare(Fields.class, type, 3, b -> 1, id -> null));
		assertThrows(IllegalArgumentException.class, () -> LogRegistry.register(r -> r.register(list)));
		assertThrows(IllegalArgumentException.class,
				() -> LogRegistry.register(r -> r.register(list.logTypeId, list.name, list)));
		assertThrows(IllegalArgumentException.class, () -> LogRegistry.register(r -> r.register(sorted)));
		assertThrows(IllegalArgumentException.class, () -> LogRegistry.register(r -> r.register(grid.getBmapMeta())));
		assertThrows(IllegalArgumentException.class, () -> LogRegistry.register(r -> r.register(grid.getPmapMeta())));
	}

	public abstract static class AbstractSchemaBase extends Bean {
		private static final Map1Meta<String, Long> META = Map1Meta.get(String.class, Long.class);

		public static void registerLogs(LogRegistration batch) {
			if (!batch.enter(AbstractSchemaBase.class))
				return;
			batch.register(META);
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteByte(0);
		}

		@Override
		public void decode(Zeze.Serialize.IByteBuffer bb) {
			bb.SkipUnknownField(ByteBuffer.BEAN);
		}
	}

	public static final class ConcreteSchemaSub extends AbstractSchemaBase {
	}

	@Test
	public void abstractBaseEntersWithoutLogOneWhileConcreteSubclassRegistersLogOne() {
		var batch = new LogRegistration();
		batch.includeBean(ConcreteSchemaSub.class);
		assertTrue(batch.factories.containsKey(Map1Meta.get(String.class, Long.class).logTypeId));
		assertTrue(batch.factories.containsKey(LogOneMeta.get(ConcreteSchemaSub.class).logTypeId));
		assertFalse(batch.factories.containsKey(Bean.hash32(
				"Zeze.Transaction.Collections.LogOne<" + AbstractSchemaBase.class.getName() + '>')));
		assertEquals(2, batch.factories.size());

		var direct = new LogRegistration();
		assertThrows(IllegalArgumentException.class, () -> direct.enter(DynamicBean.class));
		assertThrows(IllegalArgumentException.class, () -> direct.enter(DynamicBean.class));
	}

	@Test
	@SuppressWarnings("DataFlowIssue")
	public void dynamicFieldAndRegistrationValidateArgumentsEagerly() {
		var ownerId = Bean.hash64(Fields.class.getName() + ".validation");
		assertThrows(IllegalArgumentException.class,
				() -> DynamicField.declare(Fields.class, ownerId, 0, b -> 1, id -> null));
		assertThrows(IllegalArgumentException.class,
				() -> DynamicField.declare(Fields.class, ownerId, -1, b -> 1, id -> null));
		assertThrows(IllegalArgumentException.class,
				() -> DynamicField.declare(Fields.class, ownerId, Bean.MAX_VARIABLE_ID + 1, b -> 1, id -> null));
		assertThrows(NullPointerException.class,
				() -> DynamicField.declare(null, ownerId, 10, b -> 1, id -> null));
		assertThrows(NullPointerException.class,
				() -> DynamicField.declare(Fields.class, ownerId, 10, null, id -> null));
		assertThrows(NullPointerException.class,
				() -> DynamicField.declare(Fields.class, ownerId, 10, b -> 1, null));

		var field = DynamicField.declare(Fields.class, ownerId, 10, b -> 1, id -> null);
		assertThrows(NullPointerException.class, () -> field.bindLog(12345, null));
		assertThrows(IllegalArgumentException.class,
				() -> field.bindLog(LogRegistry.DYNAMIC_FIELD_LOG, (varId, in) -> {
					throw new AssertionError();
				}));
		assertDoesNotThrow(() -> List2Meta.createDynamic(field));

		var batch = new LogRegistration();
		assertThrows(NullPointerException.class, () -> batch.register(12345, null, (varId, in) -> {
			throw new AssertionError();
		}));
		assertThrows(NullPointerException.class, () -> batch.register(12345, "NullDecoder", null));
		assertThrows(NullPointerException.class, () -> batch.register((DynamicField)null));
		assertThrows(NullPointerException.class, () -> batch.register((Zeze.Transaction.Collections.LogMeta)null));
	}
}
