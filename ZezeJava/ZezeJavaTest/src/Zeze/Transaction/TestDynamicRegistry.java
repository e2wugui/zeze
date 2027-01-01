package Zeze.Transaction;

import java.util.HashMap;
import java.util.List;
import Zeze.Builtin.Timer.BTimer;
import Zeze.Builtin.Timer.tNodes;
import Zeze.Builtin.Timer.TimerCustomData;
import Zeze.Metadata.DynamicRegistry;
import Zeze.Metadata.Schema;
import Zeze.Metadata.SchemaAssembler;
import Zeze.Metadata.SchemaCompatibility;
import Zeze.Metadata.SchemaSnapshot;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.RawBean;
import demo.Game.BTimerPayload;
import demo.Module1.BOnlyData;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestDynamicRegistry {
	@Test
	public void dataOnlyCandidateRequiresDataOnlyDynamic() {
		var registry = new DynamicRegistry(Schema.dynamicDataOnly("onlyData")
				.candidate(1L, BOnlyData.class).build());
		assertInstanceOf(BOnlyData.class, registry.requireData(1L));
		assertNull(registry.create(1L));

		for (var builder : List.of(Schema.dynamicBeanOnly("requiresBean"), Schema.dynamicBeanData("requiresBean"))) {
			var invalid = new DynamicRegistry(builder
					.candidate(1L, BOnlyData.class).build());
			assertThrows(IllegalArgumentException.class, () -> invalid.create(1L));
		}
	}

	@Test
	public void extensionMatchesPersistedSchemaAndWireType() {
		var schemas = new SchemaAssembler().assemble(List.of(new tNodes()));
		var timer = schemas.beans().get("Zeze.Builtin.Timer.BTimer");
		assertEquals("demo.Game.BTimerPayload", timer.fields().get(4).dynamicBeans().get(BTimerPayload.TYPEID));
		assertTrue(schemas.beans().containsKey("demo.Game.BTimerPayload"));
		var data = new BTimerPayload();
		data.setTargetId(42);
		var original = new BTimer();
		original.getCustomData().setBean(data);
		var bytes = ByteBuffer.Allocate();
		original.encode(bytes);
		var restored = new BTimer();
		restored.decode(bytes);
		assertEquals(42, assertInstanceOf(BTimerPayload.class, restored.getCustomData().getBean()).getTargetId());
		assertEquals(0, bytes.size());
	}

	@Test
	public void removingAnExtensionBreaksCompatibilityWithStoredSchema() {
		var previous = new SchemaAssembler().assemble(List.of(new tNodes()));
		var current = new SchemaAssembler().assemble(List.of(new tNodes()));
		SchemaCompatibility.checkAndMerge(previous, current, true);
		var beans = new HashMap<>(current.beans());
		var timer = beans.get(BTimer.class.getName());
		var fields = new HashMap<>(timer.fields());
		var field = fields.get(4);
		var candidates = new HashMap<>(field.dynamicBeans());
		beans.remove(candidates.remove(BTimerPayload.TYPEID));
		fields.put(4, new SchemaSnapshot.Field(4, field.name(), field.typeName(), field.keyName(),
				field.valueName(), candidates));
		beans.put(timer.name(), new SchemaSnapshot.Bean(timer.name(), false, fields, timer.deletedFields()));
		var withoutExtension = new SchemaSnapshot(current.appVersion(), current.tables(), beans);
		assertThrows(IllegalStateException.class, () ->
				SchemaCompatibility.checkAndMerge(previous, withoutExtension, true));
	}

	@Test
	public void undeclaredClassOnClasspathIsNotDiscovered() {
		var field = new TimerCustomData();
		assertThrows(IllegalArgumentException.class, () -> field.setBean(new demo.Bean1()));
		assertThrows(IllegalArgumentException.class, () -> field.setBean(new RawBean(demo.Bean1.TYPEID)));
		assertThrows(IllegalStateException.class, () -> field.newBean(demo.Bean1.TYPEID));
		var bytes = ByteBuffer.Allocate();
		bytes.WriteLong(demo.Bean1.TYPEID);
		new demo.Bean1().encode(bytes);
		var wire = bytes.Copy();
		field.decode(bytes);
		assertTrue(field.isUnknown());
		assertNull(field.createValue(demo.Bean1.TYPEID));
		assertThrows(UnknownDynamicTypeException.class, field::getBean);
		var output = ByteBuffer.Allocate();
		field.copy().encode(output);
		assertArrayEquals(wire, output.Copy());
	}

	@Test
	public void rejectsConflictingCandidatesAndUnknownIds() {
		var conflicting = new DynamicRegistry(Schema.dynamicBeanData("test")
				.candidate(BValue.TYPEID, BValue.class)
				.candidate(BValue.TYPEID, BSimple.class)
				.build());
		assertThrows(IllegalStateException.class, () -> conflicting.require(BValue.TYPEID));

		var reservedZero = new DynamicRegistry(Schema.dynamicBeanData("test")
				.candidate(0L, BSimple.class)
				.build());
		assertThrows(IllegalArgumentException.class, () -> reservedZero.require(0L));

		var missingSchema = new DynamicRegistry(Schema.dynamicBeanOnly("test")
				.candidate(1L, EmptyBean.class)
				.build());
		assertThrows(IllegalStateException.class, () -> missingSchema.require(1L));

		var valid = new DynamicRegistry(Schema.dynamicBeanData("test")
				.candidate(BValue.TYPEID, BValue.class)
				.build());
		assertThrows(IllegalArgumentException.class, () -> valid.require(BSimple.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> valid.requireData(BSimple.TYPEID));
		assertInstanceOf(BValue.class, valid.require(BValue.TYPEID));
		assertInstanceOf(BValue.Data.class, valid.requireData(BValue.TYPEID));
	}

	@Test
	public void registrySupportsSymmetricDataLookupAndUnifiedUndeclaredException() {
		var closed = demo.Module1.ValuePayload.REGISTRY;
		var simpleData = new BSimple.Data();
		assertEquals(2L, closed.id(simpleData));
		assertInstanceOf(BSimple.Data.class, closed.requireData(2L));
		assertThrows(IllegalArgumentException.class, () -> closed.requireData(999L));
		assertThrows(IllegalArgumentException.class, () -> closed.id(new BValue()));
		assertThrows(IllegalArgumentException.class, () -> closed.id(new BValue.Data()));

		var open = demo.Module1.CustomPayload.REGISTRY;
		assertEquals(BSimple.TYPEID, open.id(simpleData));
		assertInstanceOf(BSimple.Data.class, open.requireData(BSimple.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> open.requireData(999L));
		assertThrows(IllegalArgumentException.class, () -> open.id(new BValue.Data()));
	}

	@Test
	public void unknownReplacementCannotBeEditedOrInjected() {
		var value = new TimerCustomData();
		var delta = ByteBuffer.Allocate();
		delta.WriteByte(LogDynamic.REPLACE_TAG);
		delta.WriteLong(999);
		delta.WriteByte(0);
		delta.WriteByte(0);
		value.applyDelta(delta);
		assertTrue(value.isUnknown());
		assertEquals(999, value.getTypeId());
		assertThrows(IllegalArgumentException.class, () -> new Zeze.Builtin.Timer.OnlineTimerData().assign(value));
		assertThrows(IllegalArgumentException.class, () -> value.setBean(((DynamicBean)value).currentValue()));
		var edit = ByteBuffer.Allocate();
		edit.WriteByte(LogDynamic.EDIT_TAG);
		edit.WriteLong(999);
		edit.WriteByte(0);
		edit.WriteByte(0);
		assertThrows(UnknownDynamicTypeException.class, () -> value.applyDelta(edit));
		var corrupt = ByteBuffer.Allocate();
		corrupt.WriteLong(123);
		corrupt.WriteTag(0, 1, ByteBuffer.BYTES);
		corrupt.WriteUInt(100);
		assertThrows(RuntimeException.class, () -> value.decode(corrupt));
		assertEquals(999, value.getTypeId());
	}

	@Test
	public void detachedValueKeepsItsIdentityAcrossThreads() throws Exception {
		var field = new TimerCustomData();
		field.setBean(new BTimerPayload());
		int hash = field.hashCode();
		try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
			pool.submit(() -> {
				assertEquals(BTimerPayload.TYPEID, field.getTypeId());
				assertEquals(hash, field.hashCode());
				var restored = new TimerCustomData();
				restored.decode(ByteBuffer.encode(field));
				assertEquals(field, restored);
			}).get();
		}
	}
}
