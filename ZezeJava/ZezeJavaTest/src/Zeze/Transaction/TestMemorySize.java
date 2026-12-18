package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import demo.App;
import demo.Bean1;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@NullMarked
public class TestMemorySize {
	@BeforeEach
	public void before() throws Exception {
		demo.App.getInstance().Start();
	}

	@Test
	public void testMemorySize() throws Exception {
		var table = requireNonNull(App.Instance.demo_Module1).tMemorySize();
		var app = requireNonNull(App.Instance.Zeze);
		Assertions.assertEquals(0, table.getCacheSize());
		for (long key : new long[]{1, 2}) {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.insert(key, new Bean1());
				return Procedure.Success;
			}, "Insert_" + key).call());
			Assertions.assertEquals(key, table.getCacheSize());
		}
		for (long key : new long[]{2, 1}) {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.remove(key);
				return Procedure.Success;
			}, "Remove_" + key).call());
			Assertions.assertEquals(key - 1, table.getCacheSize());
		}
	}

	@Test
	public void testMemoryCache() {
		var table = requireNonNull(App.Instance.demo_Module1).tMemorySize();
		var app = requireNonNull(App.Instance.Zeze);
		Assertions.assertEquals(0, app.newProcedure(() -> {
			table.remove(9L);
			return 0;
		}, "clearColdKey").call());

		var oldSize = table.getCacheSize();
		Assertions.assertEquals(1, app.newProcedure(() -> {
			table.getOrAdd(9L);
			return 1;
		}, "rollbackWithoutPreRead").call());
		var newSize = table.getCacheSize();
		Assertions.assertEquals(oldSize, newSize);

		Assertions.assertEquals(0, app.newProcedure(() -> {
			table.remove(8L);
			return 0;
		}, "testMemoryCache").call());

		oldSize = table.getCacheSize();
		for (int i = 0; i < 0x40; i++) {
			int j = i;
			int r = i & 1;
			boolean mutate = (i & 8) != 0;
			boolean readAgain = (i & 16) != 0;
			boolean remove = (i & 32) != 0;
			Assertions.assertEquals(r, app.newProcedure(() -> {
				if (r == 1) {
					Bean1 v = null;
					switch ((j >> 1) & 3) {
					case 0:
						v = table.get(8L);
						break;
					case 1:
						v = table.getOrAdd(8L);
						break;
					case 2:
						v = new Bean1(11);
						table.tryAdd(8L, v);
						break;
					case 3:
						v = new Bean1(22);
						table.put(8L, v);
						break;
					}
					if (v != null && mutate)
						v.setV1(123);
				} else
					table.get(8L);
				if (readAgain)
					table.get(8L);
				if (remove)
					table.remove(8L);
				return r;
			}, "testMemoryCache" + i).call());
			Assertions.assertEquals(oldSize, table.getCacheSize(), "case=" + i);
		}
	}
}
