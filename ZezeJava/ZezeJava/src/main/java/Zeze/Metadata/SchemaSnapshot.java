package Zeze.Metadata;

import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import Zeze.Metadata.RelationalSchema.RelationalTable;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Transaction.DatabaseRelationalMapping;
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/** V4 数据库结构快照。兼容性和历史合并见 {@link SchemaCompatibility}。 */
public class SchemaSnapshot implements Serializable {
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
				if (dynamicBeans.putIfAbsent(typeId, className) != null)
					throw new IllegalStateException("Duplicate dynamic wireId " + typeId + " in " + name);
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
				addVariable(v);
			}
			for (int count = readCount(bb); count > 0; --count) {
				var v = new Variable();
				v.decode(bb);
				if (variables.containsKey(v.id) || deletedVars.putIfAbsent(v.id, v) != null)
					throw new IllegalStateException("Duplicate deleted field " + name + "." + v.id);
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
			if (deletedVars.containsKey(var.id) || variables.putIfAbsent(var.id, var) != null)
				throw new IllegalStateException("Duplicate field " + name + "." + var.id);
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
		final LongHashMap<Schema.BeanDef> beansByTypeId = new LongHashMap<>();
	}

	@Nullable Definitions definitions;

	public long getAppVersion() {
		return appVersion;
	}

	public void setAppVersion(long version) {
		appVersion = version;
	}

	SchemaSnapshot copy() {
		var result = new SchemaSnapshot();
		copyTo(result);
		return result;
	}

	/** 深复制 V4 持久化字段，追加到装配结果时仍检查同名冲突。 */
	void copyTo(SchemaSnapshot result) {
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
			addTable(table);
		}
		for (int count = readCount(bb); count > 0; --count) {
			var bean = new Bean();
			bean.decode(bb);
			addBean(bean);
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

	public RelationalTable newRelationalTable(DatabaseRelationalMapping mapping, String name, @Nullable SchemaSnapshot previous) {
		return RelationalSchema.build(this, previous, mapping, name);
	}
}
