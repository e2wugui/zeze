package Zeze.Util;

import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestJsonCustomArrayTypeSafety {
	public static class Item {
		public int value;
	}

	public static class Holder {
		public Item @Nullable [] items;
	}

	@Test
	public void unsupportedArrayKeepsItsDeclaredType() {
		var itemField = java.util.Arrays.stream(Json.instance.getClassMeta(Holder.class).fieldMetas)
				.filter(meta -> meta.field.getName().equals("items")).findFirst().orElseThrow();
		assertSame(Item[].class, itemField.klass);
		var holder = new Holder();
		assertThrows(InstantiationException.class, () -> new JsonReader().buf("{items:[{value:7}]}").parse(holder));
		assertNull(holder.items);
	}
}
