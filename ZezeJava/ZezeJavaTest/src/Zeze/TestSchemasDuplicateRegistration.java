package Zeze;

import Zeze.Metadata.SchemaSnapshot;
import Zeze.Serialize.ByteBuffer;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Fast
public class TestSchemasDuplicateRegistration {
	@Test
	public void duplicateFieldIdsPreserveFirstDefinition() {
		var bean = new SchemaSnapshot.Bean("value", false);
		var original = new SchemaSnapshot.Variable();
		original.id = 1;
		original.name = "first";
		var duplicate = new SchemaSnapshot.Variable();
		duplicate.id = 1;
		duplicate.name = "second";
		bean.addVariable(original);
		assertThrows(IllegalStateException.class, () -> bean.addVariable(duplicate));
		assertSame(original, bean.getVariables().get(1));

		for (int active = 0; active <= 2; active++) {
			var bytes = ByteBuffer.Allocate();
			bytes.WriteString("value");
			bytes.WriteBool(false);
			bytes.WriteInt(active);
			if (active == 0)
				bytes.WriteInt(2);
			original.encode(bytes);
			if (active == 1)
				bytes.WriteInt(1);
			duplicate.encode(bytes);
			if (active == 2)
				bytes.WriteInt(0);
			var decoded = new SchemaSnapshot.Bean();
			assertThrows(IllegalStateException.class, () -> decoded.decode(bytes));
			var fields = active == 0 ? decoded.getDeletedVars() : decoded.getVariables();
			assertEquals("first", fields.get(1).name);
		}
	}

	@Test
	public void duplicateWireIdsPreserveFirstCandidate() {
		var bytes = ByteBuffer.Allocate();
		bytes.WriteInt(1);
		for (var text : new String[]{"item", "dynamic", "", ""})
			bytes.WriteString(text);
		bytes.WriteInt(2);
		for (var candidate : new String[]{"First", "Second"}) {
			bytes.WriteLong(42);
			bytes.WriteString(candidate);
		}
		var field = new SchemaSnapshot.Variable();
		assertThrows(IllegalStateException.class, () -> field.decode(bytes));
		assertEquals("First", field.dynamicBeans.get(42));
	}

	@Test
	public void rejectedBeanAndTablePreserveOriginalRegistrations() {
		var schemas = new SchemaSnapshot();
		var bean = new SchemaSnapshot.Bean("value", false);
		var table = new SchemaSnapshot.Table("table", "long", "value");
		schemas.addBean(bean);
		schemas.addTable(table);

		assertThrows(IllegalStateException.class, () -> schemas.addBean(new SchemaSnapshot.Bean("value", true)));
		assertThrows(IllegalStateException.class, () -> schemas.addTable(new SchemaSnapshot.Table("table", "int", "value")));
		var other = new SchemaSnapshot();
		other.addBean(new SchemaSnapshot.Bean("value", true));
		assertThrows(IllegalStateException.class, () -> schemas.decode(ByteBuffer.encode(other)));
		other.addTable(new SchemaSnapshot.Table("table", "int", "value"));
		assertThrows(IllegalStateException.class, () -> schemas.decode(ByteBuffer.encode(other)));

		assertSame(bean, schemas.beans.get("value"));
		assertSame(table, schemas.tables.get("table"));
	}
}
