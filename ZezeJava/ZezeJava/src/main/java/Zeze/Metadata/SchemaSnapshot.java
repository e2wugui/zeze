package Zeze.Metadata;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** 不可变的持久化逻辑结构。索引只用于查找，V4 编码顺序由 SchemaCodecV4 定义。 */
public record SchemaSnapshot(long appVersion,
							 Map<String, Table> tables,
							 Map<String, Bean> beans) {
	public SchemaSnapshot {
		tables = freeze(tables, Table::name);
		beans = freeze(beans, Bean::name);
	}

	public record Table(String name,
						String keyName,
						String valueName,
						int version) {
		public Table {
			if (name.isBlank())
				throw new IllegalArgumentException("table name is blank");
			Objects.requireNonNull(keyName);
			Objects.requireNonNull(valueName);
		}

		public Table(String name, String keyName, String valueName) {
			this(name, keyName, valueName, 0);
		}
	}

	public record Field(int id,
						String name,
						String typeName,
						String keyName,
						String valueName,
						Map<Long, String> dynamicBeans) {
		public Field {
			// V4 的空字符串有含义，WriteString(null) 会丢失 null 与空串的区别。
			Objects.requireNonNull(name);
			Objects.requireNonNull(typeName);
			Objects.requireNonNull(keyName);
			Objects.requireNonNull(valueName);
			dynamicBeans = Map.copyOf(dynamicBeans);
		}

		public Field(int id, String name, String typeName) {
			this(id, name, typeName, "", "", Map.of());
		}

		/** 解析 V4 keyName 编码：空串返回空列表，单键直接返回，GTable 复合键按逗号保留空段拆分。 */
		List<String> keyNames() {
			if (keyName.isEmpty())
				return List.of();
			return keyName.indexOf(',') < 0 ? List.of(keyName) : List.of(keyName.split(",", -1));
		}
	}

	public record Bean(String name,
					   boolean isBeanKey,
					   Map<Integer, Field> fields,
					   Map<Integer, Field> deletedFields) {
		public Bean {
			Objects.requireNonNull(name);
			fields = freeze(fields, Field::id);
			deletedFields = freeze(deletedFields, Field::id);
			for (var id : deletedFields.keySet()) {
				if (fields.containsKey(id))
					throw new IllegalStateException("Duplicate deleted field " + name + "." + id);
			}
		}

		public Bean(String name, boolean isBeanKey, Field... fields) {
			this(name, isBeanKey, List.of(fields), List.of());
		}

		public Bean(String name, boolean isBeanKey, Iterable<Field> fields, Iterable<Field> deletedFields) {
			this(name, isBeanKey, index(name, fields), index(name, deletedFields));
		}

		private static Map<Integer, Field> index(String name, Iterable<Field> source) {
			var result = new HashMap<Integer, Field>();
			for (var field : source) {
				if (result.putIfAbsent(field.id(), field) != null)
					throw new IllegalStateException("Duplicate field " + name + "." + field.id());
			}
			return result;
		}
	}

	// 公开的 record 构造器也必须保证查找键与实际编码的名称或字段 ID 一致。
	private static <K, V> Map<K, V> freeze(Map<K, V> source, Function<V, K> keyOf) {
		if (source.isEmpty())
			return Map.of();
		var copy = HashMap.<K, V>newHashMap(source.size());
		source.forEach((key, value) -> {
			if (!keyOf.apply(value).equals(key) || copy.putIfAbsent(key, value) != null)
				throw new IllegalArgumentException("Invalid schema index key " + key);
		});
		return Collections.unmodifiableMap(copy);
	}

	public static final class Builder {
		final HashMap<String, Table> tables = new HashMap<>();
		final HashMap<String, Bean> beans = new HashMap<>();
		long appVersion;

		public Builder addBean(Bean bean) {
			if (beans.putIfAbsent(bean.name(), bean) != null)
				throw new IllegalStateException("AddBean duplicate=" + bean.name());
			return this;
		}

		public Builder addTable(Table table) {
			if (tables.putIfAbsent(table.name(), table) != null)
				throw new IllegalStateException("AddTable duplicate=" + table.name());
			return this;
		}

		public Builder appVersion(long version) {
			appVersion = version;
			return this;
		}

		public SchemaSnapshot build() {
			return new SchemaSnapshot(appVersion, tables, beans);
		}
	}

	public Builder toBuilder() {
		var builder = new Builder().appVersion(appVersion);
		builder.tables.putAll(tables);
		builder.beans.putAll(beans);
		return builder;
	}
}
