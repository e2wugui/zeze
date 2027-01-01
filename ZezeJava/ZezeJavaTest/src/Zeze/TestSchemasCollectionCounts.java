package Zeze;

import Zeze.Metadata.SchemaSnapshot;
import Zeze.Metadata.SchemaCompatibility;
import Zeze.Metadata.SchemaSnapshot.Bean;
import Zeze.Metadata.SchemaSnapshot.Table;
import Zeze.Metadata.SchemaSnapshot.Field;
import java.util.Map;
import Zeze.Metadata.SchemaCodecV4;
import java.util.function.Consumer;
import java.util.ArrayList;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.NioByteBuffer;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestSchemasCollectionCounts {
	private static ByteBuffer variablePrefix() {
		var bb = beanPrefix();
		bb.WriteInt(1);
		bb.WriteInt(1);
		for (var s : new String[]{"field", "dynamic", "", ""})
			bb.WriteString(s);
		return bb;
	}

	private static ByteBuffer beanPrefix() {
		var bb = ByteBuffer.Allocate();
		bb.WriteInt(0);
		bb.WriteInt(1);
		bb.WriteString("Bean");
		bb.WriteBool(false);
		return bb;
	}

	private static void rejects(Consumer<IByteBuffer> decode, ByteBuffer bytes) {
		assertAll(
				() -> assertThrows(IllegalArgumentException.class, () -> decode.accept(ByteBuffer.Wrap(bytes.Copy()))),
				() -> assertThrows(IllegalArgumentException.class, () -> decode.accept(NioByteBuffer.Wrap(bytes.Copy()))));
	}

	@Test
	void rejectsNegativeCountsAtEverySchemaCollectionBoundary() {
		var cases = new ArrayList<Executable>();
		for (int count : new int[]{-1, Integer.MIN_VALUE}) {
			var tables = ByteBuffer.Allocate();
			tables.WriteInt(count);
			tables.WriteInt(0);
			cases.add(() -> rejects(SchemaCodecV4::decode, tables));
			var beans = ByteBuffer.Allocate();
			beans.WriteInt(0);
			beans.WriteInt(count);
			cases.add(() -> rejects(SchemaCodecV4::decode, beans));
			var variables = beanPrefix();
			variables.WriteInt(count);
			variables.WriteInt(0);
			cases.add(() -> rejects(SchemaCodecV4::decode, variables));
			var deleted = beanPrefix();
			deleted.WriteInt(0);
			deleted.WriteInt(count);
			cases.add(() -> rejects(SchemaCodecV4::decode, deleted));
			var dynamics = variablePrefix();
			dynamics.WriteInt(count);
			cases.add(() -> rejects(SchemaCodecV4::decode, dynamics));
		}
		assertAll(cases);
	}

	@Test
	void preservesLegacyEmptySchemasAndSignedCountEncoding() {
		var legacy = ByteBuffer.Allocate();
		legacy.WriteInt(0);
		legacy.WriteInt(0); // 旧格式没有 appVersion 尾部。
		var empty = SchemaCodecV4.decode(legacy);
		assertEquals(0, empty.appVersion());

		var variable = new SchemaSnapshot.Field(1, "field", "dynamic", "", "", java.util.Map.of(7L, "Payload"));
		var deleted = new SchemaSnapshot.Field(2, "old", "long");
		var schema = new SchemaSnapshot.Builder().appVersion(123)
				.addBean(new SchemaSnapshot.Bean("Bean", false, java.util.List.of(variable), java.util.List.of(deleted)))
				.addTable(new SchemaSnapshot.Table("Table", "long", "Bean")).build();
		var bytes = SchemaCodecV4.encode(schema);
		for (IByteBuffer input : new IByteBuffer[]{ByteBuffer.Wrap(bytes.Copy()),
				NioByteBuffer.Wrap(bytes.Copy())}) {
			var decoded = SchemaCodecV4.decode(input);
			assertEquals(123, decoded.appVersion());
			assertEquals("Bean", decoded.tables().get("Table").valueName());
			assertEquals("Payload", decoded.beans().get("Bean").fields().get(1).dynamicBeans().get(7L));
			assertEquals("old", decoded.beans().get("Bean").deletedFields().get(2).name());
			assertEquals(input.getWriteIndex(), input.getReadIndex());
		}
	}

	@Test
	void deterministicEncodingMatchesLegacyLayout() {
		var expected = ByteBuffer.Allocate();
		expected.WriteInt(2);
		for (var name : new String[]{"a", "z"}) {
			expected.WriteString(name);
			expected.WriteString("long");
			expected.WriteString("B");
			expected.WriteInt(3);
		}
		expected.WriteInt(2);
		for (var name : new String[]{"B", "C"}) {
			expected.WriteString(name);
			expected.WriteBool(false);
			for (int start : new int[]{1, 3}) {
				expected.WriteInt(2);
				for (int id = start; id <= start + 1; ++id) {
					expected.WriteInt(id);
					for (var text : new String[]{"f" + id, "dynamic", "", ""})
						expected.WriteString(text);
					expected.WriteInt(2);
					expected.WriteLong(-10);
					expected.WriteString("C");
					expected.WriteLong(7);
					expected.WriteString("B");
				}
			}
		}
		var legacy = SchemaCodecV4.decode(ByteBuffer.Wrap(expected.Copy()));
		assertEquals(0, legacy.appVersion());
		expected.WriteLong(123);
		var builder = new SchemaSnapshot.Builder().appVersion(123);
		for (var name : new String[]{"z", "a"})
			builder.addTable(new SchemaSnapshot.Table(name, "long", "B", 3));
		var dynamic = new java.util.LinkedHashMap<Long, String>();
		dynamic.put(7L, "B");
		dynamic.put(-10L, "C");
		for (var name : new String[]{"C", "B"}) {
			var fields = new ArrayList<SchemaSnapshot.Field>();
			for (int id = 4; id > 0; --id)
				fields.add(new SchemaSnapshot.Field(id, "f" + id, "dynamic", "", "", dynamic));
			builder.addBean(new SchemaSnapshot.Bean(name, false, fields.subList(2, 4), fields.subList(0, 2)));
			fields.clear();
		}
		var snapshot = builder.build();
		builder.appVersion(456).addTable(new SchemaSnapshot.Table("later", "int", "C"));
		assertArrayEquals(expected.Copy(), SchemaCodecV4.encode(snapshot).Copy());
		var restored = SchemaCodecV4.decode(expected);
		assertEquals(snapshot, restored);
		assertEquals(snapshot.hashCode(), restored.hashCode());
		assertNotEquals(snapshot, legacy);
		assertNotEquals(snapshot, builder.build());
		assertFalse(SchemaCompatibility.checkAndMerge(snapshot, restored, false).changed());
		assertTrue(SchemaCompatibility.checkAndMerge(legacy, snapshot, false).changed());
		assertTrue(SchemaCompatibility.checkAndMerge(null, snapshot, false).changed());
	}

	@Test
	void recordConstructorsProtectIndexesAndRejectLossyInput() {
		var field = new Field(1, "x", "int");
		var bean = new Bean("B", false, field);
		var table = new Table("t", "long", "B");
		assertThrows(IllegalArgumentException.class, () -> new SchemaSnapshot(0, Map.of("s", table), Map.of()));
		assertThrows(IllegalArgumentException.class, () -> new SchemaSnapshot(0, Map.of(), Map.of("A", bean)));
		assertThrows(IllegalArgumentException.class, () -> new Bean("B", false, Map.of(2, field), Map.of()));
		assertThrows(IllegalArgumentException.class, () -> new Bean("B", false, Map.of(), Map.of(2, field)));
		assertThrows(IllegalStateException.class, () -> new Bean("B", false, Map.of(1, field), Map.of(1, field)));
		assertThrows(NullPointerException.class, () -> new Field(1, "x", "int", null, "", Map.of()));
		assertThrows(NullPointerException.class, () -> new Field(1, "x", "dynamic", "", "",
				java.util.Collections.singletonMap(1L, null)));
		var source = new java.util.HashMap<>(Map.of(1, field));
		var frozen = new Bean("B", false, source, Map.of());
		source.clear();
		assertEquals(bean, frozen);
		assertThrows(UnsupportedOperationException.class, () -> frozen.fields().entrySet().iterator().next().setValue(field));
	}

	@Test
	void retainedHistoryCanMakeDifferentInputsEquivalent() {
		var stored = new SchemaSnapshot.Builder().addTable(new Table("t", "long", "B"))
				.addBean(new Bean("B", false, new Field(1, "x", "int"))).build();
		var missing = new SchemaSnapshot.Builder().build();
		var result = SchemaCompatibility.checkAndMerge(stored, missing, false);
		assertEquals(stored, result.snapshot());
		assertFalse(result.changed());
		assertTrue(SchemaCompatibility.checkAndMerge(stored, missing.toBuilder().appVersion(1).build(), false).changed());
	}

	@Test
	void rejectsTrailingBytesAfterAppVersion() {
		var snapshot = new SchemaSnapshot.Builder().appVersion(7)
				.addBean(new Bean("B", false, new Field(1, "x", "int")))
				.addTable(new Table("t", "long", "B"))
				.build();
		var bytes = SchemaCodecV4.encode(snapshot);
		bytes.WriteByte(1);
		assertAll(
				() -> assertThrows(IllegalStateException.class, () -> SchemaCodecV4.decode(ByteBuffer.Wrap(bytes.Copy()))),
				() -> assertThrows(IllegalStateException.class, () -> SchemaCodecV4.decode(NioByteBuffer.Wrap(bytes.Copy()))));
	}
}
