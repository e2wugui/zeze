package Zeze.Metadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.stream.Collectors;
import Zeze.Metadata.SchemaSnapshot.Variable;
import Zeze.Transaction.DatabaseRelationalMapping;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/** SQL 列按字段 ID 路径匹配，名称仅用于物理列。 */
public final class RelationalSchema {
	private static final Logger logger = LogManager.getLogger(RelationalSchema.class);
	public static final Comparator<Column> COLUMN_ORDER = (a, b) -> Arrays.compare(a.varIds, b.varIds);

	public static class Column {
		public final String name;
		public final int[] varIds;
		public final String sqlType;

		// 辅助信息
		public final int variableId;
		public final String variableTypeName;

		@Override
		public String toString() {
			return name + ':' + variableId + ":" + sqlType;
		}

		public Column(String name, int[] varIds, Variable variable, String sqlType) {
			this.name = name;
			this.varIds = varIds;
			this.variableId = variable.id;
			this.variableTypeName = variable.typeName;
			this.sqlType = sqlType;
		}
	}

	public record ColumnChange(Column previous, Column current) {
	}

	public static class RelationalTable {
		public final String tableName;
		public final ArrayList<Column> current;
		public final String currentKeyColumns;
		private @Nullable String previousKeyColumns; // 旧key列序（主键未变时不重建，避免InnoDB整表拷贝）
		public final ArrayList<Column> previous = new ArrayList<>();

		public @Nullable String getPreviousKeyColumns() {
			return previousKeyColumns;
		}

		// diff 结果
		public final ArrayList<ColumnChange> change = new ArrayList<>();
		public final ArrayList<Column> add = new ArrayList<>();
		public final ArrayList<Column> remove = new ArrayList<>();

		@Override
		public String toString() {
			return tableName +
					" add:" + add +
					" change:" + change +
					" remove:" + remove;
		}

		public RelationalTable(String name) {
			this(name, new ArrayList<>(), "");
		}

		public RelationalTable(String name, ArrayList<Column> current, String currentKeyColumns) {
			tableName = name;
			this.current = current;
			this.currentKeyColumns = currentKeyColumns;
		}

		public String createTableSql() {
			return createTableSql(true);
		}

		public String createTableSql(boolean ifNotExists) {
			if (current.isEmpty())
				throw new IllegalStateException("no column");
			var sql = new StringBuilder(ifNotExists ? "CREATE TABLE IF NOT EXISTS " : "CREATE TABLE ");
			sql.append(tableName).append('(');
			for (var column : current)
				sql.append(column.name).append(' ').append(column.sqlType).append(',');
			return sql.append("PRIMARY KEY(").append(currentKeyColumns).append("))").toString();
		}

		/** 两组列均按字段 ID 路径排序。重复计算时清除上次的差异。 */
		public void diff() {
			change.clear();
			add.clear();
			remove.clear();

			int i = 0, j = 0;
			while (i < current.size() && j < previous.size()) {
				var cur = current.get(i);
				var old = previous.get(j);
				int cmp = COLUMN_ORDER.compare(cur, old);
				if (cmp < 0) {
					add.add(cur);
					i++;
				} else if (cmp > 0) {
					remove.add(old);
					j++;
				} else {
					if (needsChange(tableName, old, cur))
						change.add(new ColumnChange(old, cur));
					i++;
					j++;
				}
			}
			while (i < current.size())
				add.add(current.get(i++));
			while (j < previous.size())
				remove.add(previous.get(j++));
		}

		public String previousName(Column column) {
			for (var pair : change) {
				if (pair.current() == column)
					return pair.previous().name;
			}
			return column.name;
		}
	}

	private final SchemaSnapshot schemas;
	private final ArrayList<Column> columns;
	private final DatabaseRelationalMapping mapping;
	private final HashSet<String> ancestors = new HashSet<>();

	private RelationalSchema(SchemaSnapshot schemas, ArrayList<Column> columns, DatabaseRelationalMapping mapping) {
		this.schemas = schemas;
		this.columns = columns;
		this.mapping = mapping;
	}

	public static @Nullable RelationalTable build(SchemaSnapshot schemas, @Nullable SchemaSnapshot previous, Zeze.Transaction.Table table) {
		return table.getDatabase() instanceof DatabaseRelationalMapping mapping
				? build(schemas, previous, mapping, table.getName()) : null;
	}

	/** 按表名分别从当前和历史快照展开列，历史中缺席的表按新表处理。 */
	static RelationalTable build(SchemaSnapshot schemas, @Nullable SchemaSnapshot previous, DatabaseRelationalMapping mapping,
								 String name) {
		var table = schemas.tables.get(name);
		if (table == null)
			throw new IllegalStateException("schema table not found: " + name);
		var current = new ArrayList<Column>();
		var keys = expandColumns(schemas, table, current, mapping);
		var result = new RelationalTable(name, current, keys);
		logger.info("current.columns={}", current);
		if (previous != null) {
			var old = previous.tables.get(name);
			if (old != null) {
				result.previousKeyColumns = expandColumns(previous, old, result.previous, mapping);
				logger.info("previous.columns={}", result.previous);
				result.diff();
			}
		}
		logger.info("current={}", result);
		return result;
	}

	private static String expandColumns(SchemaSnapshot schemas, SchemaSnapshot.Table table, ArrayList<Column> columns,
						DatabaseRelationalMapping mapping) {
		var builder = new RelationalSchema(schemas, columns, mapping);
		var key = new Variable();
		key.id = 1;
		key.name = "__key";
		key.typeName = table.keyName;
		builder.expand(key, key.name, new int[]{1}, true);
		int keyCount = columns.size();
		var value = new Variable();
		value.id = 2;
		value.typeName = table.valueName;
		builder.expand(value, "", new int[]{2}, false);
		// 主键路径以 1 开头，值列以 2 开头，排序后主键始终在前。
		columns.sort(COLUMN_ORDER);
		var names = new HashMap<String, Column>();
		for (var column : columns) {
			var other = names.putIfAbsent(column.name, column);
			if (other != null)
				throw new IllegalStateException("duplicate column name '" + column.name + "': varIds "
						+ Arrays.toString(other.varIds) + " vs " + Arrays.toString(column.varIds));
		}
		return columns.subList(0, keyCount).stream().map(c -> c.name).collect(Collectors.joining(","));
	}

	private static int[] append(int[] path, int id) {
		var result = Arrays.copyOf(path, path.length + 1);
		result[path.length] = id;
		return result;
	}

	private void expand(Variable variable, String name, int[] path, boolean key) {
		var type = variable.typeName;
		var bean = schemas.beans.get(type);
		if (bean != null) {
			if (!ancestors.add(type))
				throw new IllegalStateException("Recursive relational field " + name);
			for (var field : bean.getVariables().values())
				expand(field, name.isEmpty() ? field.name : name + "_" + field.name, append(path, field.id), key);
			ancestors.remove(type);
			return;
		}
		var sql = mapping.getSqlTypeMap().get(type);
		if (sql == null && !key && type.equals("decimal"))
			sql = mapping.getDecimalValueSqlType();
		if (sql == null)
			throw new UnsupportedOperationException("unknown sql type=" + type);
		if (key && type.equals("string"))
			sql = mapping.getKeyStringType();
		int dimensions = switch (type) {
			case "vector2", "vector2int" -> 2;
			case "vector3", "vector3int" -> 3;
			case "vector4", "quaternion" -> 4;
			default -> 0;
		};
		if (dimensions == 0)
			columns.add(new Column(name, path, variable, sql));
		for (int i = 0; i < dimensions; i++)
			columns.add(new Column(name + "_" + "xyzw".charAt(i), append(path, i + 1), variable, sql));
	}

	private enum SqlFamily {
		NUMBER, BYTES, INT_VECTOR, FLOAT_VECTOR, JSON, GRID, DECIMAL
	}

	private enum SqlType {
		BYTE(SqlFamily.NUMBER, 1), SHORT(SqlFamily.NUMBER, 2), INT(SqlFamily.NUMBER, 3),
		LONG(SqlFamily.NUMBER, 4), FLOAT(SqlFamily.NUMBER, 5), DOUBLE(SqlFamily.NUMBER, 6),
		STRING(SqlFamily.BYTES, 1), BINARY(SqlFamily.BYTES, 2),
		INT_VECTOR(SqlFamily.INT_VECTOR, 1), FLOAT_VECTOR(SqlFamily.FLOAT_VECTOR, 1),
		JSON(SqlFamily.JSON, 1), GRID(SqlFamily.GRID, 1), DECIMAL(SqlFamily.DECIMAL, 1);

		final SqlFamily family;
		final int rank;

		SqlType(SqlFamily family, int rank) {
			this.family = family;
			this.rank = rank;
		}

		static SqlType of(String type) {
			return switch (type) {
				case "bool", "byte" -> BYTE;
				case "short" -> SHORT;
				case "int" -> INT;
				case "long" -> LONG;
				case "float" -> FLOAT;
				case "double" -> DOUBLE;
				case "string" -> STRING;
				case "binary" -> BINARY;
				case "vector2int", "vector3int" -> INT_VECTOR;
				case "vector2", "vector3", "vector4", "quaternion" -> FLOAT_VECTOR;
				case "dynamic", "list", "array", "set", "map", "sortedmap" -> JSON;
				case "gtable" -> GRID;
				case "decimal" -> DECIMAL;
				default -> throw new UnsupportedOperationException("unknown type=" + type);
			};
		}
	}

	private static boolean needsChange(String table, Column previous, Column current) {
		var from = SqlType.of(previous.variableTypeName);
		var to = SqlType.of(current.variableTypeName);
		if (from.family != to.family || from.rank > to.rank)
			throw new IllegalStateException("Incompatible column " + table + "." + previous.name
					+ " (" + previous.variableTypeName + ") -> " + current.name + " (" + current.variableTypeName + ")");
		return from != to || !previous.name.equals(current.name);
	}
}
