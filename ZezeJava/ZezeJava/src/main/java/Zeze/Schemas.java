package Zeze;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import Zeze.Schema.Extension;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Transaction.DatabaseRelationalMapping;
import Zeze.Util.LongHashMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/** V4 数据库结构快照。兼容性和历史合并见 {@link SchemaCompatibility}。 */
public class Schemas implements Serializable {
	private static final Logger logger = LogManager.getLogger(Schemas.class);

	private static int readCount(IByteBuffer bb) {
		int count = bb.ReadInt(); // Schema 既有格式使用有符号整数，不能改成 ReadUInt。
		if (count < 0)
			throw new IllegalArgumentException("negative schema collection count: " + count);
		return count;
	}

	public static class Variable implements Serializable {
		public int id;
		public String name = "";
		public String typeName = "";
		public String keyName = "";
		public String valueName = "";

		// 如果是dynamic，下面的变量定义它静态包含的可能的Beans；
		// 错误检查定义：1. 旧的映射不能被删除；2. typeId映射的className不能改变；
		public final LongHashMap<String> dynamicBeans = new LongHashMap<>();

		@Override
		public void decode(IByteBuffer bb) {
			id = bb.ReadInt();
			name = bb.ReadString();
			typeName = bb.ReadString();
			keyName = bb.ReadString();
			valueName = bb.ReadString();

			for (var count = readCount(bb); count > 0; --count) {
				var typeId = bb.ReadLong();
				var className = bb.ReadString();
				dynamicBeans.put(typeId, className);
			}
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteInt(id);
			bb.WriteString(name);
			bb.WriteString(typeName);
			bb.WriteString(keyName);
			bb.WriteString(valueName);

			bb.WriteInt(dynamicBeans.size()); // size
			for (var it = dynamicBeans.iterator(); it.moveToNext(); ) {
				bb.WriteLong(it.key());
				bb.WriteString(it.value());
			}
		}
	}

	public static class Bean implements Serializable {
		public String name = "";
		private final ConcurrentHashMap<Integer, Variable> variables = new ConcurrentHashMap<>();
		boolean isBeanKey;
		private final ConcurrentHashMap<Integer, Variable> deletedVars = new ConcurrentHashMap<>();

		public final ConcurrentHashMap<Integer, Variable> getVariables() {
			return variables;
		}

		public final ConcurrentHashMap<Integer, Variable> getDeletedVars() {
			return deletedVars;
		}

		public Bean() {
		}

		public Bean(String name, boolean isBeanKey) {
			this.name = name;
			this.isBeanKey = isBeanKey;
		}

		public String getName() {
			return name;
		}

		@Override
		public void decode(IByteBuffer bb) {
			name = bb.ReadString();
			isBeanKey = bb.ReadBool();
			for (int count = readCount(bb); count > 0; --count) {
				var v = new Variable();
				v.decode(bb);
				getVariables().put(v.id, v);
			}
			for (int count = readCount(bb); count > 0; --count) {
				var v = new Variable();
				v.decode(bb);
				deletedVars.put(v.id, v);
			}
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteString(name);
			bb.WriteBool(isBeanKey);
			bb.WriteInt(getVariables().size());
			for (var v : getVariables().values())
				v.encode(bb);
			bb.WriteInt(deletedVars.size());
			for (var v : deletedVars.values())
				v.encode(bb);
		}

		public final void addVariable(Variable var) {
			getVariables().put(var.id, var);
		}
	}

	public static class Table implements Serializable {
		public String name = ""; // FullName, sample: demo_Module1_Table1
		public String keyName = "";
		public String valueName = "";
		public int version;
		private transient @Nullable Schemas owner;

		public Table() {
		}

		public Table(String n, String k, String v) {
			this(n, k, v, 0);
		}

		public Table(String n, String k, String v, int version) {
			if (n.isBlank())
				throw new IllegalArgumentException("table name is blank");
			name = n;
			keyName = k;
			valueName = v;
			this.version = version;
		}

		@Override
		public void decode(IByteBuffer bb) {
			name = bb.ReadString();
			keyName = bb.ReadString();
			valueName = bb.ReadString();
			version = bb.ReadInt();
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteString(name);
			bb.WriteString(keyName);
			bb.WriteString(valueName);
			bb.WriteInt(version);
		}

		public String buildRelationalColumns(ArrayList<Column> columns, DatabaseRelationalMapping mapping) {
			if (owner == null)
				throw new IllegalStateException("Schemas.Table is not compiled: " + name);
			return RelationalSchema.build(owner, this, columns, mapping);
		}
	}

	public final ConcurrentHashMap<String, Table> tables = new ConcurrentHashMap<>();
	public final ConcurrentHashMap<String, Bean> beans = new ConcurrentHashMap<>();
	private long appVersion;

	public long getAppVersion() {
		return appVersion;
	}

	public void setAppVersion(long version) {
		appVersion = version;
	}

	/** 兼容已有开表调用。只在检查通过后执行备份，历史快照由发布阶段重新计算。 */
	public void checkCompatible(@Nullable Schemas other, Application app) throws Exception {
		app.backupTables(SchemaCompatibility.check(other, this,
				app.getConfig().getAllowSchemasReuseVariableIdWithSameType()).backups());
	}

	@Override
	public void decode(IByteBuffer bb) {
		for (int count = readCount(bb); count > 0; --count) {
			var table = new Table();
			table.decode(bb);
			if (tables.put(table.name, table) != null)
				throw new IllegalStateException("duplicate table=" + table.name);
		}
		for (int count = readCount(bb); count > 0; --count) {
			var bean = new Bean();
			bean.decode(bb);
			if (beans.put(bean.name, bean) != null)
				throw new IllegalStateException("duplicate bean=" + bean.name);
		}
		// 新增的appPublishVersion在旧版里面可能没有。
		if (bb.getWriteIndex() > bb.getReadIndex())
			appVersion = bb.ReadLong();
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteInt(tables.size());
		for (var table : tables.values())
			table.encode(bb);
		bb.WriteInt(beans.size());
		for (var bean : beans.values())
			bean.encode(bb);
		bb.WriteLong(appVersion);
	}

	/** 仅为旧的 Table.buildRelationalColumns 入口关联快照。兼容性检查不依赖此步骤。 */
	public void compile() {
		for (var table : tables.values())
			table.owner = this;
	}

	private final SchemaBuilder.Declarations declarations = new SchemaBuilder.Declarations();
	private final HashMap<String, Bean> assembledBeans = new HashMap<>();
	private final HashMap<String, Table> assembledTables = new HashMap<>();

	public Schemas() {
	}

	protected Schemas(List<Extension> definitions) {
		registerExtensions(definitions);
	}

	public final synchronized void registerExtensions(List<Extension> definitions) {
		declarations.registerExtensions(definitions);
	}

	public final synchronized void assemble(Iterable<? extends Zeze.Transaction.Table> registered) {
		var fresh = new Schemas();
		var graph = new SchemaBuilder(fresh, declarations);
		for (var table : registered) {
			var def = Schema.tableDefOf(table);
			if (def != null && !table.isMemory())
				graph.add(table.getName(), def);
		}
		// Keep explicit hand-written entries, replace the previous generated graph as a unit.
		for (var name : fresh.beans.keySet()) {
			if (beans.get(name) != assembledBeans.get(name))
				throw new IllegalStateException("Conflicting bean schema " + name);
		}
		for (var name : fresh.tables.keySet()) {
			if (tables.get(name) != assembledTables.get(name))
				throw new IllegalStateException("Conflicting table schema " + name);
		}
		assembledBeans.forEach(beans::remove);
		assembledTables.forEach(tables::remove);
		assembledBeans.clear();
		assembledTables.clear();
		fresh.beans.values().forEach(this::addBean);
		fresh.tables.values().forEach(this::addTable);
		assembledBeans.putAll(fresh.beans);
		assembledTables.putAll(fresh.tables);
	}

	final synchronized Schemas forTable(String name, Schema.TableDef definition) {
		var pending = new Schemas();
		new SchemaBuilder(pending, declarations).add(name, definition);
		return pending;
	}

	final synchronized void install(Schemas pending) {
		pending.tables.values().forEach(table -> table.owner = this);
		assembledTables.putAll(pending.tables);
		tables.putAll(pending.tables);
		pending.beans.forEach((name, bean) -> {
			if (beans.putIfAbsent(name, bean) == null)
				assembledBeans.put(name, bean);
		});
	}

	public void addBean(Bean bean) {
		if (beans.putIfAbsent(bean.name, bean) != null)
			throw new IllegalStateException("AddBean duplicate=" + bean.name);
	}

	public void addTable(Table table) {
		if (tables.putIfAbsent(table.name, table) != null)
			throw new IllegalStateException("AddTable duplicate=" + table.name);
	}

	public static class Column {
		public final String name;
		public final int [] varIds;
		public final String sqlType;

		// 辅助信息
		public final int variableId;
		public final String variableTypeName;

		// diff 时设置，可能。
		public @Nullable Column change;

		@Override
		public String toString() {
			return name + ':' + variableId + ":" + sqlType;
		}

		public Column(String name, int [] varIds, Variable variable,
					  String sqlType) {
			this.name = name;
			this.varIds = varIds;
			this.variableId = variable.id;
			this.variableTypeName = variable.typeName;
			this.sqlType = sqlType;
		}
	}

	public static class ColumnComparator implements Comparator<Column> {
		@Override
		public int compare(Column o1, Column o2) {
			return Arrays.compare(o1.varIds, o2.varIds);
		}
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
		public final ArrayList<Column> change = new ArrayList<>();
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
			var sb = new StringBuilder();
			sb.append(ifNotExists ? "CREATE TABLE IF NOT EXISTS " : "CREATE TABLE ").append(tableName).append('(');
			for (var c : current)
				sb.append(c.name).append(' ').append(c.sqlType).append(',');
			sb.append("PRIMARY KEY(");
			sb.append(currentKeyColumns);
			sb.append("))"); // end table
			return sb.toString();
		}

		public void diff() {
			RelationalSchema.diff(this);
		}
	}

	public static RelationalTable newRelationalTable(DatabaseRelationalMapping mapping, Table cur, @Nullable Table other) {
		var current = new ArrayList<Column>();
		var currentKeyColumns = cur.buildRelationalColumns(current, mapping);
		var relational = new RelationalTable(cur.name, current, currentKeyColumns);

		// 若存在旧表定义，则构建旧列并计算表结构变更差异。
		logger.info("current.columns={}", relational.current);
		if (other != null) {
			relational.previousKeyColumns = other.buildRelationalColumns(relational.previous, mapping);
			logger.info("previous.columns={}", relational.previous);
			relational.diff();
		}
		logger.info("current={}", relational);
		return relational;
	}

	public @Nullable RelationalTable newRelationalTable(Application zeze , Zeze.Transaction.Table table) {
		if (table.getDatabase() instanceof DatabaseRelationalMapping mapping) {
			var cur = tables.get(table.getName());
			if (cur == null)
				throw new IllegalStateException("schema table not found: " + table.getName());
			var previous = zeze.getSchemasPrevious();
			var other = previous != null ? previous.tables.get(table.getName()) : null;
			return newRelationalTable(mapping, cur, other);
		}
		return null;
	}
}
