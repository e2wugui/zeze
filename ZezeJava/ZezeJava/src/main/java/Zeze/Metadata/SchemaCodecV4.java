package Zeze.Metadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import Zeze.Metadata.SchemaSnapshot.Bean;
import Zeze.Metadata.SchemaSnapshot.Field;
import Zeze.Metadata.SchemaSnapshot.Table;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;

/** zeze.Schemas.V4 的完整记录，集合长度沿用有符号整数。 */
public final class SchemaCodecV4 {
	private SchemaCodecV4() {
	}

	public static SchemaSnapshot decode(IByteBuffer bb) {
		var builder = new SchemaSnapshot.Builder();
		for (int n = readCount(bb); n > 0; --n)
			builder.addTable(new Table(bb.ReadString(), bb.ReadString(), bb.ReadString(), bb.ReadInt()));
		for (int n = readCount(bb); n > 0; --n)
			builder.addBean(new Bean(bb.ReadString(), bb.ReadBool(), readFields(bb), readFields(bb)));
		// 早期 V4 没有 appVersion 尾部。
		if (bb.getWriteIndex() > bb.getReadIndex())
			builder.appVersion(bb.ReadLong());
		if (bb.getReadIndex() != bb.getWriteIndex())
			throw new IllegalStateException("Unexpected trailing schema bytes: " + (bb.getWriteIndex() - bb.getReadIndex()));
		return builder.build();
	}

	private static ArrayList<Field> readFields(IByteBuffer bb) {
		var fields = new ArrayList<Field>();
		for (int n = readCount(bb); n > 0; --n) {
			int id = bb.ReadInt();
			var name = bb.ReadString();
			var type = bb.ReadString();
			var key = bb.ReadString();
			var value = bb.ReadString();
			int count = readCount(bb);
			Map<Long, String> dynamic = count == 0 ? Map.of() : new HashMap<>();
			for (; count > 0; --count) {
				long wireId = bb.ReadLong();
				if (dynamic.putIfAbsent(wireId, bb.ReadString()) != null)
					throw new IllegalStateException("Duplicate dynamic wireId " + wireId + " in " + name);
			}
			fields.add(new Field(id, name, type, key, value, dynamic));
		}
		return fields;
	}

	private static int readCount(IByteBuffer bb) {
		int count = bb.ReadInt();
		if (count < 0)
			throw new IllegalArgumentException("negative schema collection count: " + count);
		return count;
	}

	public static ByteBuffer encode(SchemaSnapshot snapshot) {
		var bb = ByteBuffer.Allocate(1024);
		bb.WriteInt(snapshot.tables().size());
		for (var name : sortedKeys(snapshot.tables(), String[]::new)) {
			var table = snapshot.tables().get(name);
			bb.WriteString(table.name());
			bb.WriteString(table.keyName());
			bb.WriteString(table.valueName());
			bb.WriteInt(table.version());
		}
		bb.WriteInt(snapshot.beans().size());
		for (var name : sortedKeys(snapshot.beans(), String[]::new)) {
			var bean = snapshot.beans().get(name);
			bb.WriteString(bean.name());
			bb.WriteBool(bean.isBeanKey());
			writeFields(bb, bean.fields());
			writeFields(bb, bean.deletedFields());
		}
		bb.WriteLong(snapshot.appVersion());
		return bb;
	}

	private static void writeFields(ByteBuffer bb, Map<Integer, Field> fields) {
		bb.WriteInt(fields.size());
		if (fields.isEmpty())
			return;
		for (var id : sortedKeys(fields, Integer[]::new)) {
			var field = fields.get(id);
			bb.WriteInt(field.id());
			bb.WriteString(field.name());
			bb.WriteString(field.typeName());
			bb.WriteString(field.keyName());
			bb.WriteString(field.valueName());
			bb.WriteInt(field.dynamicBeans().size());
			if (!field.dynamicBeans().isEmpty()) {
				for (var wireId : sortedKeys(field.dynamicBeans(), Long[]::new)) {
					bb.WriteLong(wireId);
					bb.WriteString(field.dynamicBeans().get(wireId));
				}
			}
		}
	}

	private static <K extends Comparable<K>> K[] sortedKeys(Map<K, ?> index, java.util.function.IntFunction<K[]> array) {
		var keys = index.keySet().toArray(array);
		Arrays.sort(keys);
		return keys;
	}
}
