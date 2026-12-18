package Benchmark;

import harness.Bench;
import java.util.ArrayList;
import Zeze.Transaction.Collections.PMap1;
import Zeze.Util.Benchmark;
import org.junit.jupiter.api.Test;

@Bench
public class PMapLogTypeIdHash32Cache {
	public int size;
	@Test
	public void testCreatePMap() {
		var count = 1000_0000;
		var b = new Benchmark();
		var maps = new ArrayList<PMap1<String, String>>();
		for (int i = 0; i < count; ++i) {
			maps.add(new PMap1<>(String.class, String.class));
		}
		b.report("create PMap1", count);
		org.junit.jupiter.api.Assertions.assertEquals(count, maps.size());
		size = maps.size();
	}
}
