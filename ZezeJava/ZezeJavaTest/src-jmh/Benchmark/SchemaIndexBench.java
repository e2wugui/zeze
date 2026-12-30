package Benchmark;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import Zeze.Serialize.ByteBuffer;
import org.openjdk.jmh.annotations.*;

/** 单次操作处理一整批 V4 表记录。比较冻结、查询、相等判断与确定性编码的总成本。 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class SchemaIndexBench {
	@Param({"TREE", "COPY", "HASH", "LINKED"})
	public String kind;

	@Param({"1024"})
	public int count;

	public record Row(String name, String key, String value, int version) {
	}

	private byte[] bytes;
	private Map<String, Row> index;
	private Map<String, Row> other;
	private String[] lookups;

	@Setup
	public void setup() {
		var bb = ByteBuffer.Allocate();
		bb.WriteInt(count);
		lookups = new String[count];
		for (int i = 0; i < count; i++) {
			String name = "demo_Module_Table_" + i;
			bb.WriteString(name);
			bb.WriteString("long");
			bb.WriteString("demo.Module.Value");
			bb.WriteInt(i);
			lookups[i] = "demo_Module_Table_" + (i * 997 % count);
		}
		bytes = bb.Copy();
		index = decode();
		other = decode();
	}

	@Benchmark
	public Map<String, Row> decode() {
		var bb = ByteBuffer.Wrap(bytes);
		var map = new HashMap<String, Row>();
		for (int i = bb.ReadInt(); i > 0; --i) {
			var row = new Row(bb.ReadString(), bb.ReadString(), bb.ReadString(), bb.ReadInt());
			map.put(row.name(), row);
		}
		return switch (kind) {
			case "TREE" -> Collections.unmodifiableMap(new TreeMap<>(map));
			case "COPY" -> Map.copyOf(map);
			case "HASH" -> Collections.unmodifiableMap(new HashMap<>(map));
			case "LINKED" -> Collections.unmodifiableMap(new LinkedHashMap<>(new TreeMap<>(map)));
			default -> throw new IllegalArgumentException(kind);
		};
	}

	@Benchmark
	public int lookup() {
		int sum = 0;
		for (var key : lookups)
			sum += index.get(key).version();
		return sum;
	}

	@Benchmark
	public boolean equal() {
		return index.equals(other);
	}

	@Benchmark
	public ByteBuffer encode() {
		var bb = ByteBuffer.Allocate(bytes.length);
		bb.WriteInt(count);
		if (kind.equals("COPY") || kind.equals("HASH")) {
			var keys = index.keySet().toArray(String[]::new);
			java.util.Arrays.sort(keys);
			for (var key : keys)
				write(bb, index.get(key));
		} else {
			for (var row : index.values())
				write(bb, row);
		}
		return bb;
	}

	private static void write(ByteBuffer bb, Row row) {
		bb.WriteString(row.name());
		bb.WriteString(row.key());
		bb.WriteString(row.value());
		bb.WriteInt(row.version());
	}
}
