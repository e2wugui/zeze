package Zeze.Metadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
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

		boolean sameDefinition(Variable other) {
			return id == other.id && name.equals(other.name) && typeName.equals(other.typeName)
					&& keyName.equals(other.keyName) && valueName.equals(other.valueName)
					&& dynamicBeans.equals(other.dynamicBeans);
		}

		Variable copy() {
			var result = new Variable();
			result.id = id;
			result.name = name;
			result.typeName = typeName;
			result.keyName = keyName;
			result.valueName = valueName;
			result.dynamicBeans.putAll(dynamicBeans);
			return result;
		}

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

		Bean copy() {
			var result = new Bean(name, isBeanKey);
			variables.forEach((id, field) -> result.variables.put(id, field.copy()));
			deletedVars.forEach((id, field) -> result.deletedVars.put(id, field.copy()));
			return result;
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

		Table copy() {
			return new Table(name, keyName, valueName, version);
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
	}

	public final ConcurrentHashMap<String, Table> tables = new ConcurrentHashMap<>();
	public final ConcurrentHashMap<String, Bean> beans = new ConcurrentHashMap<>();
	private long appVersion;

	// 仅运行中的装配结果需要定义身份和 typeId。V4 编解码、历史合并和 copy 不携带这些引用。
	static final class Definitions {
		final HashMap<String, Schema.Definition> byName = new HashMap<>();
		final LongHashMap<Schema.BeanDef> byId = new LongHashMap<>();
	}

	@Nullable Definitions definitions;

	public long getAppVersion() {
		return appVersion;
	}

	public void setAppVersion(long version) {
		appVersion = version;
	}

	Schemas copy() {
		var result = new Schemas();
		copyTo(result);
		return result;
	}

	/** 深复制 V4 持久化字段，追加到装配结果时仍检查同名冲突。 */
	void copyTo(Schemas result) {
		result.appVersion = appVersion;
		for (var table : tables.values())
			result.addTable(table.copy());
		for (var bean : beans.values())
			result.addBean(bean.copy());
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

	/** 按表名分别从当前和历史快照展开列，历史中缺席的表按新表处理。 */
	public RelationalTable newRelationalTable(DatabaseRelationalMapping mapping, String name, @Nullable Schemas previous) {
		var table = tables.get(name);
		if (table == null)
			throw new IllegalStateException("schema table not found: " + name);
		var current = new ArrayList<Column>();
		var keys = RelationalSchema.build(this, table, current, mapping);
		var relational = new RelationalTable(name, current, keys);
		logger.info("current.columns={}", current);
		if (previous != null) {
			var old = previous.tables.get(name);
			if (old != null) {
				relational.previousKeyColumns = RelationalSchema.build(previous, old, relational.previous, mapping);
				logger.info("previous.columns={}", relational.previous);
				relational.diff();
			}
		}
		logger.info("current={}", relational);
		return relational;
	}

	public @Nullable RelationalTable newRelationalTable(@Nullable Schemas previous, Zeze.Transaction.Table table) {
		return table.getDatabase() instanceof DatabaseRelationalMapping mapping
				? newRelationalTable(mapping, table.getName(), previous) : null;
	}
}
