package Zeze;

import Zeze.Metadata.SchemaSnapshot;
import Zeze.Metadata.SchemaCodecV4;
import Zeze.Serialize.ByteBuffer;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Fast
public class TestSchemasDuplicateRegistration {
	@Test
	public void duplicateFieldIdsPreserveFirstDefinition() {
		var original = new SchemaSnapshot.Field(1, "first", "long");
		var duplicate = new SchemaSnapshot.Field(1, "second", "long");
		assertThrows(IllegalStateException.class, () -> new SchemaSnapshot.Bean("value", false, original, duplicate));

		for (int active = 0; active <= 2; active++) {
			var bytes = ByteBuffer.Allocate();
			bytes.WriteInt(0);
			bytes.WriteInt(1);
			bytes.WriteString("value");
			bytes.WriteBool(false);
			bytes.WriteInt(active);
			if (active == 0)
				bytes.WriteInt(2);
			writeField(bytes, "first");
			if (active == 1)
				bytes.WriteInt(1);
			writeField(bytes, "second");
			if (active == 2)
				bytes.WriteInt(0);
			assertThrows(IllegalStateException.class, () -> SchemaCodecV4.decode(bytes));
		}
	}

	private static void writeField(ByteBuffer bytes, String name) {
		bytes.WriteInt(1);
		for (var text : new String[]{name, "long", "", ""})
			bytes.WriteString(text);
		bytes.WriteInt(0);
	}

	@Test
	public void duplicateWireIdsAreRejected() {
		var bytes = ByteBuffer.Allocate();
		bytes.WriteInt(0);
		bytes.WriteInt(1);
		bytes.WriteString("value");
		bytes.WriteBool(false);
		bytes.WriteInt(1);
		bytes.WriteInt(1);
		for (var text : new String[]{"item", "dynamic", "", ""})
			bytes.WriteString(text);
		bytes.WriteInt(2);
		for (var candidate : new String[]{"First", "Second"}) {
			bytes.WriteLong(42);
			bytes.WriteString(candidate);
		}
		bytes.WriteInt(0);
		assertThrows(IllegalStateException.class, () -> SchemaCodecV4.decode(bytes));
	}

	@Test
	public void rejectedBeanAndTablePreserveOriginalRegistrations() {
		var schemas = new SchemaSnapshot.Builder();
		var bean = new SchemaSnapshot.Bean("value", false);
		var table = new SchemaSnapshot.Table("table", "long", "value");
		schemas.addBean(bean);
		schemas.addTable(table);

		assertThrows(IllegalStateException.class, () -> schemas.addBean(new SchemaSnapshot.Bean("value", true)));
		assertThrows(IllegalStateException.class, () -> schemas.addTable(new SchemaSnapshot.Table("table", "int", "value")));
		for (boolean duplicateTable : new boolean[]{true, false}) {
			var bytes = ByteBuffer.Allocate();
			bytes.WriteInt(duplicateTable ? 2 : 0);
			if (!duplicateTable)
				bytes.WriteInt(2);
			for (int i = 0; i < 2; i++) {
				bytes.WriteString("duplicate");
				if (duplicateTable) {
					bytes.WriteString("long");
					bytes.WriteString("value");
				} else {
					bytes.WriteBool(false);
					bytes.WriteInt(0);
				}
				bytes.WriteInt(0);
			}
			if (duplicateTable)
				bytes.WriteInt(0);
			assertThrows(IllegalStateException.class, () -> SchemaCodecV4.decode(bytes));
		}

		assertSame(bean, schemas.build().beans().get("value"));
		assertSame(table, schemas.build().tables().get("table"));
	}
}
