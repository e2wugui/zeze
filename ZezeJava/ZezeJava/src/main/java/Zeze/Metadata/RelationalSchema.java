package Zeze.Metadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import Zeze.Metadata.SchemaSnapshot.Field;
import Zeze.Transaction.DatabaseRelationalMapping;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/** SQL 列按字段 ID 路径匹配，名称仅用于物理列。 */
public final class RelationalSchema {
	private static final Logger logger = LogManager.getLogger(RelationalSchema.class);
	public static final Comparator<Column> COLUMN_ORDER = (a, b) -> Arrays.compare(a.varIds, b.varIds);

	public static final class Column {
		public final String name;
		private final int[] varIds;
		public final String sqlType;

		// 辅助信息
		public final int variableId;
		public final String variableTypeName;

		@Override
		public String toString() {
			return name + ':' + variableId + ":" + sqlType;
		}

		public Column(String name, int[] varIds, Field variable, String sqlType) {
			this.name = name;
			this.varIds = varIds.clone();
			this.variableId = variable.id();
			this.variableTypeName = variable.typeName();
			this.sqlType = sqlType;
		}
	}

	public record ColumnChange(Column previous, Column current) {
	}

	/** 与实际物理列对账后的不可变 DDL 变更计划，保证崩溃重启后可幂等重放。 */
	public record AlterPlan(List<Column> add,
							List<Column> remove,
							List<ColumnChange> change,
							boolean healed,
							boolean rebuildPrimaryKey) {
		public AlterPlan {
			add = List.copyOf(add);
			remove = List.copyOf(remove);
			change = List.copyOf(change);
		}

		public boolean isEmpty() {
			return add.isEmpty() && remove.isEmpty() && change.isEmpty();
		}
	}

	public static final class RelationalTable {
		public final String tableName;
		public final List<Column> current;
		public final String currentKeyColumns;
		private final @Nullable String previousKeyColumns; // 旧key列序（主键未变时不重建，避免InnoDB整表拷贝）
		public final List<Column> previous;

		// diff 结果（不可变）
		public final List<ColumnChange> change;
		public final List<Column> add;
		public final List<Column> remove;

		public @Nullable String getPreviousKeyColumns() {
			return previousKeyColumns;
		}

		@Override
		public String toString() {
			return tableName +
					" add:" + add +
					" change:" + change +
					" remove:" + remove;
		}

		public static RelationalTable diff(String name, List<Column> current, List<Column> previous) {
			var sortedCurrent = new ArrayList<>(current);
			sortedCurrent.sort(COLUMN_ORDER);
			var sortedPrevious = new ArrayList<>(previous);
			sortedPrevious.sort(COLUMN_ORDER);
			return new RelationalTable(name, sortedCurrent, "", sortedPrevious, null);
		}

		private RelationalTable(String name, List<Column> current, String currentKeyColumns,
								@Nullable List<Column> previous, @Nullable String previousKeyColumns) {
			tableName = name;
			this.current = List.copyOf(current);
			this.currentKeyColumns = currentKeyColumns;
			this.previousKeyColumns = previousKeyColumns;
			if (previous == null) {
				this.previous = List.of();
				this.add = List.of();
				this.remove = List.of();
				this.change = List.of();
				return;
			}
			this.previous = List.copyOf(previous);
			var added = new ArrayList<Column>();
			var removed = new ArrayList<Column>();
			var changed = new ArrayList<ColumnChange>();
			int i = 0, j = 0;
			while (i < this.current.size() && j < this.previous.size()) {
				var cur = this.current.get(i);
				var old = this.previous.get(j);
				int cmp = COLUMN_ORDER.compare(cur, old);
				if (cmp < 0) {
					added.add(cur);
					i++;
				} else if (cmp > 0) {
					removed.add(old);
					j++;
				} else {
					if (needsChange(tableName, old, cur))
						changed.add(new ColumnChange(old, cur));
					i++;
					j++;
				}
			}
			while (i < this.current.size())
				added.add(this.current.get(i++));
			while (j < this.previous.size())
				removed.add(this.previous.get(j++));
			this.add = List.copyOf(added);
			this.remove = List.copyOf(removed);
			this.change = List.copyOf(changed);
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

		/** 按实际物理列集合对账，返回幂等可重放的不可变变更计划（rename 按依赖拓扑排序，支持同次升级复用旧列名）。 */
		public AlterPlan reconcile(Predicate<String> hasPhysicalColumn) {
			boolean rebuildPk = previousKeyColumns != null && !currentKeyColumns.equals(previousKeyColumns);
			if (add.isEmpty() && remove.isEmpty() && change.isEmpty()) {
				var missing = new ArrayList<Column>();
				for (var c : current) {
					if (!hasPhysicalColumn.test(c.name))
						missing.add(c);
				}
				return new AlterPlan(missing, List.of(), List.of(), !missing.isEmpty(), rebuildPk);
			}
			var vacated = new HashSet<String>();
			var pendingRemove = new ArrayList<Column>();
			for (var c : remove) {
				if (hasPhysicalColumn.test(c.name)) {
					pendingRemove.add(c);
					vacated.add(c.name.toLowerCase(Locale.ROOT));
				}
			}
			var pendingChange = new ArrayList<ColumnChange>();
			var deferredRenames = new ArrayList<ColumnChange>();
			for (var pair : change) {
				var prevName = pair.previous().name;
				var curName = pair.current().name;
				if (prevName.equalsIgnoreCase(curName)) {
					if (hasPhysicalColumn.test(prevName))
						pendingChange.add(pair);
				} else if (hasPhysicalColumn.test(prevName)) {
					deferredRenames.add(pair);
				}
			}
			// 拓扑展开 rename：仅当目标名尚未存在或将被前面的 DROP/RENAME 腾出时才应用，
			// 既保证 rename 链顺序正确，也让崩溃重放时已完成的改名不会被重复执行。
			boolean progress = true;
			while (progress && !deferredRenames.isEmpty()) {
				progress = false;
				var remaining = new ArrayList<ColumnChange>();
				for (var pair : deferredRenames) {
					var curName = pair.current().name;
					var curKey = curName.toLowerCase(Locale.ROOT);
					if (!hasPhysicalColumn.test(curName) || vacated.contains(curKey)) {
						pendingChange.add(pair);
						vacated.remove(curKey);
						vacated.add(pair.previous().name.toLowerCase(Locale.ROOT));
						progress = true;
					} else {
						remaining.add(pair);
					}
				}
				deferredRenames = remaining;
			}
			var pendingAdd = new ArrayList<Column>();
			for (var c : add) {
				if (!hasPhysicalColumn.test(c.name) || vacated.contains(c.name.toLowerCase(Locale.ROOT)))
					pendingAdd.add(c);
			}
			return new AlterPlan(pendingAdd, pendingRemove, pendingChange, false, rebuildPk);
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
	public static RelationalTable build(SchemaSnapshot schemas, @Nullable SchemaSnapshot previous, DatabaseRelationalMapping mapping,
								 String name) {
		var table = schemas.tables().get(name);
		if (table == null)
			throw new IllegalStateException("schema table not found: " + name);
		var current = new ArrayList<Column>();
		var keys = expandColumns(schemas, table, current, mapping);
		logger.debug("current.columns={}", current);
		ArrayList<Column> previousColumns = null;
		String previousKeys = null;
		if (previous != null && !SchemaCompatibility.isOlderAppVersion(schemas, previous)) {
			var old = previous.tables().get(name);
			if (old != null) {
				previousColumns = new ArrayList<>();
				previousKeys = expandColumns(previous, old, previousColumns, mapping);
				logger.debug("previous.columns={}", previousColumns);
			}
		}
		var result = new RelationalTable(name, current, keys, previousColumns, previousKeys);
		if (!result.add.isEmpty() || !result.remove.isEmpty() || !result.change.isEmpty())
			logger.info("current={}", result);
		else
			logger.debug("current={}", result);
		return result;
	}

	private static String expandColumns(SchemaSnapshot schemas, SchemaSnapshot.Table table, ArrayList<Column> columns,
						DatabaseRelationalMapping mapping) {
		var builder = new RelationalSchema(schemas, columns, mapping);
		var key = new Field(1, "__key", table.keyName());
		builder.expand(key, key.name(), new int[]{1}, true);
		int keyCount = columns.size();
		var value = new Field(2, "", table.valueName());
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

	private void expand(Field variable, String name, int[] path, boolean key) {
		var type = variable.typeName();
		var bean = schemas.beans().get(type);
		if (bean != null) {
			if (!ancestors.add(type))
				throw new IllegalStateException("Recursive relational field " + name);
			for (var field : bean.fields().values())
				expand(field, name.isEmpty() ? field.name() : name + "_" + field.name(), append(path, field.id()), key);
			ancestors.remove(type);
			return;
		}
		var builtin = BuiltinType.find(type);
		var wireType = builtin != null ? builtin.wireName : type;
		var sql = mapping.getSqlTypeMap().get(wireType);
		if (sql == null && !key && builtin == BuiltinType.DECIMAL)
			sql = mapping.getDecimalValueSqlType();
		if (sql == null)
			throw new UnsupportedOperationException("unknown sql type=" + type);
		if (key && builtin == BuiltinType.STRING)
			sql = mapping.getKeyStringType();
		int dimensions = builtin != null ? builtin.vectorDimensions : 0;
		if (dimensions == 0)
			columns.add(new Column(name, path, variable, sql));
		for (int i = 0; i < dimensions; i++)
			columns.add(new Column(name + "_" + "xyzw".charAt(i), append(path, i + 1), variable, sql));
	}

	private static boolean needsChange(String table, Column previous, Column current) {
		var from = BuiltinType.require(previous.variableTypeName);
		var to = BuiltinType.require(current.variableTypeName);
		if (from.sqlFamily != to.sqlFamily || from.sqlRank > to.sqlRank)
			throw new IllegalStateException("Incompatible column " + table + "." + previous.name
					+ " (" + previous.variableTypeName + ") -> " + current.name + " (" + current.variableTypeName + ")");
		boolean typeChanged = (!previous.sqlType.isEmpty() || !current.sqlType.isEmpty())
				? !previous.sqlType.equals(current.sqlType) : from.sqlRank != to.sqlRank;
		return typeChanged || !previous.name.equals(current.name);
	}
}
