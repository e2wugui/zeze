package Zeze.Transaction;

import java.util.List;
import Zeze.Builtin.Timer.BTimer;
import Zeze.Builtin.Timer.tNodes;
import Zeze.Builtin.Timer.TimerCustomData;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.RawBean;
import demo.Game.BTimerPayload;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestDynamicRegistry {
	@Test
	public void extensionMatchesPersistedSchemaAndWireType() {
		var schemas = new demo.Schemas();
		schemas.assemble(List.of(new tNodes()));
		schemas.compile();
		var timer = schemas.beans.get("Zeze.Builtin.Timer.BTimer");
		assertEquals("demo.Game.BTimerPayload", timer.getVariables().get(4).dynamicBeans.get(BTimerPayload.TYPEID));
		assertTrue(schemas.beans.containsKey("demo.Game.BTimerPayload"));
		new demo.Schemas(); // repeated initialization in the same JVM
		try (var ignored = schemas.enter()) {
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
	}

	@Test
	public void removingAnExtensionBreaksCompatibilityWithStoredSchema() {
		var previous = new demo.Schemas();
		var current = new demo.Schemas();
		previous.assemble(List.of(new tNodes()));
		current.assemble(List.of(new tNodes()));
		var name = "Zeze.Builtin.Timer.BTimer";
		var oldField = previous.beans.get(name).getVariables().get(4);
		var field = current.beans.get(name).getVariables().get(4);
		current.compile();
		previous.compile();
		assertTrue(field.isCompatible(name, oldField, new Zeze.Schemas.Context()));
		field.dynamicBeans.remove(BTimerPayload.TYPEID);
		assertFalse(field.isCompatible(name, oldField, new Zeze.Schemas.Context()));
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
		var conflicting = Zeze.Schema.dynamic("test").bean().data()
				.candidate(BValue.TYPEID, BValue.class)
				.candidate(BValue.TYPEID, BSimple.class)
				.build();
		assertThrows(IllegalStateException.class, () -> conflicting.require(BValue.TYPEID));

		var reservedZero = Zeze.Schema.dynamic("test").bean().data()
				.candidate(0L, BSimple.class)
				.build();
		assertThrows(IllegalArgumentException.class, () -> reservedZero.require(0L));

		var missingSchema = Zeze.Schema.dynamic("test").bean()
				.candidate(1L, EmptyBean.class)
				.build();
		assertThrows(IllegalStateException.class, () -> missingSchema.require(1L));

		var valid = Zeze.Schema.dynamic("test").bean().data()
				.candidate(BValue.TYPEID, BValue.class)
				.build();
		assertThrows(IllegalArgumentException.class, () -> valid.require(BSimple.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> valid.requireData(BSimple.TYPEID));
		assertInstanceOf(BValue.class, valid.require(BValue.TYPEID));
		assertInstanceOf(BValue.Data.class, valid.requireData(BValue.TYPEID));
	}

	@Test
	public void dynamicDefSupportsSymmetricDataLookupAndUnifiedUndeclaredException() {
		var closed = demo.Module1.ValuePayload.SCHEMA;
		var simpleData = new BSimple.Data();
		assertEquals(2L, closed.id(simpleData));
		assertInstanceOf(BSimple.Data.class, closed.requireData(2L));
		assertThrows(IllegalArgumentException.class, () -> closed.requireData(999L));
		assertThrows(IllegalArgumentException.class, () -> closed.id(new BValue()));
		assertThrows(IllegalArgumentException.class, () -> closed.id(new BValue.Data()));

		var open = demo.Module1.CustomPayload.SCHEMA;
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
	public void scopedProjectsAndFailedRegistrationsDoNotLeak() {
		var def = Zeze.Builtin.Timer.TimerCustomData.SCHEMA;
		var first = new demo.Schemas();
		var second = new Zeze.Schemas();
		var extension = Zeze.Schema.extend(def, BTimerPayload.SCHEMA);
		assertThrows(IllegalStateException.class, () -> second.registerExtensions(List.of(extension, extension)));
		try (var one = first.enter()) {
			assertInstanceOf(BTimerPayload.class, def.requireClassName(BTimerPayload.class.getName()));
			var bytes = ByteBuffer.Allocate();
			bytes.WriteLong(BTimerPayload.TYPEID);
			new BTimerPayload().encode(bytes);
			try (var two = second.enter()) {
				assertNull(def.create(BTimerPayload.TYPEID));
				assertThrows(IllegalArgumentException.class, () -> def.requireClassName(BTimerPayload.class.getName()));
				var field = new TimerCustomData();
				field.decode(bytes);
				assertTrue(field.isUnknown());
			}
			assertInstanceOf(BTimerPayload.class, def.require(BTimerPayload.TYPEID));
		}
		assertNull(def.create(BTimerPayload.TYPEID));
		second.registerExtensions(List.of(extension));
	}
}
