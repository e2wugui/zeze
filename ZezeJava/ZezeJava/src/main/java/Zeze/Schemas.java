package Zeze;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import Zeze.Schema.DynamicDef;
import Zeze.Schema.ExtensionDef;
import Zeze.Transaction.Transaction;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Transaction.DatabaseRelationalMapping;
import Zeze.Util.KVNotNull;
import Zeze.Util.LongHashMap;
import Zeze.Util.Str;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 数据库 Schema 定义与兼容性校验器：在启动期校验当前代码定义与数据库已有结构的兼容性，
 * 包括变量类型不可变更、已删除 Variable.Id 不可异型复用（允许同型恢复），以及用作键的 BeanKey 不可删减变量；
 * 同时支持生成关系表列定义与变更差异。
 */
public class Schemas implements Serializable {
	private static final Logger logger = LogManager.getLogger(Schemas.class);

	private static int readCount(IByteBuffer bb) {
		int count = bb.ReadInt(); // Schema 既有格式使用有符号整数，不能改成 ReadUInt。
		if (count < 0)
			throw new IllegalArgumentException("negative schema collection count: " + count);
		return count;
	}

	public static final class Checked {
		private @Nullable Bean previous;
		private @Nullable Bean current;

		public @Nullable Bean getPrevious() {
			return previous;
		}

		public void setPrevious(Bean value) {
			previous = value;
		}

		public @Nullable Bean getCurrent() {
			return current;
		}

		public void setCurrent(Bean value) {
			current = value;
		}

		@Override
		public int hashCode() {
			var prev = previous;
			var cur = current;
			return Objects.hashCode(prev != null ? prev.name : null) * 31
					+ Objects.hashCode(cur != null ? cur.name : null);
		}

		@Override
		public boolean equals(@Nullable Object obj) {
			if (this == obj)
				return true;
			boolean tempVar = obj instanceof Checked;
			Checked other = tempVar ? (Checked)obj : null;
			return tempVar && previous == other.previous && current == other.current;
		}
	}

	public static final class CheckResult {
		private @Nullable Bean bean;
		private final ArrayList<Consumer<Bean>> updates = new ArrayList<>();
		private final ArrayList<Consumer<Bean>> updateVariables = new ArrayList<>();

		public void setBean(Bean value) {
			bean = value;
		}

		public void addUpdate(@Nullable Consumer<Bean> update, @Nullable Consumer<Bean> updateVariable) {
			if (update != null)
				updates.add(update);
			if (updateVariable != null)
				updateVariables.add(updateVariable);
		}

		public void update() {
			var b = bean;
			if (b == null) {
				if (updates.isEmpty() && updateVariables.isEmpty())
					return;
				throw new IllegalStateException("CheckResult bean is not set");
			}
			for (var update : updates)
				update.accept(b);
			for (var update : updateVariables)
				update.accept(b);
		}
	}

	public static final class Context {
		private @Nullable Schemas current;
		private @Nullable Schemas previous;
		private final HashMap<Checked, CheckResult> checked = new HashMap<>();
		private @Nullable Config config;

		public @Nullable Schemas getCurrent() {
			return current;
		}

		public void setCurrent(Schemas value) {
			current = value;
		}

		public @Nullable Schemas getPrevious() {
			return previous;
		}

		public void setPrevious(Schemas value) {
			previous = value;
		}

		public HashMap<Checked, CheckResult> getChecked() {
			return checked;
		}

		public @Nullable Config getConfig() {
			return config;
		}

		public void setConfig(Config value) {
			config = value;
		}

		public @Nullable CheckResult getCheckResult(Bean previous, Bean current) {
			var tempVar = new Checked();
			tempVar.setPrevious(previous);
			tempVar.setCurrent(current);
			return checked.get(tempVar);
		}

		public void addCheckResult(Bean previous, Bean current, CheckResult result) {
			var tempVar = new Checked();
			tempVar.setPrevious(previous);
			tempVar.setCurrent(current);
			if (checked.put(tempVar, result) != null)
				throw new IllegalStateException("duplicate var in Checked Map");
		}

		public void update() {
			for (var result : checked.values())
				result.update();
		}
	}

	public static class Type implements Serializable {
		public String name = "";
		public String keyName = "";
		public String valueName = "";
		public transient @Nullable Type key;
		public transient @Nullable Type value;

		private static final Map<String, Integer> compatibleTable = new HashMap<>();

		static {
			compatibleTable.put("bool", 1);
			compatibleTable.put("boolean", 1);
			compatibleTable.put("byte", 1);
			compatibleTable.put("short", 1);
			compatibleTable.put("int", 1);
			compatibleTable.put("long", 1);
			compatibleTable.put("float", 1);
			compatibleTable.put("double", 1);
			compatibleTable.put("binary", 2);
			compatibleTable.put("string", 2);
			compatibleTable.put("decimal", 2);
			compatibleTable.put("list", 3);
			compatibleTable.put("array", 3);
			compatibleTable.put("set", 4);
			compatibleTable.put("map", 5);
			compatibleTable.put("vector2", 6);
			compatibleTable.put("vector2int", 6);
			compatibleTable.put("vector3", 6);
			compatibleTable.put("vector3int", 6);
			compatibleTable.put("vector4", 6);
			compatibleTable.put("quaternion", 6);
			compatibleTable.put("gtable", 7);
		}
		//VectorBean

		private static boolean isTypeNameCompatible(String typeName0, String typeName1) {
			if (typeName0.equals(typeName1))
				return true;
			var t0 = compatibleTable.get(typeName0);
			var t1 = compatibleTable.get(typeName1);
			return t0 != null && t0.equals(t1);
		}

		public boolean isCompatible(String parent, @Nullable Type other, Context context,
									@Nullable Consumer<Bean> update, @Nullable Consumer<Bean> updateVariable) {
			if (other == this)
				return true;
			if (other == null) {
				logger.error("not found other type. name={}, type=? -> {}", parent, name);
				return false;
			}
			if (!isTypeNameCompatible(name, other.name)) {
				logger.error("types are not compatible. name={}, type={} -> {}", parent, other.name, name);
				return false;
			}

			boolean res = true;
			// Name 相同的情况下，下面的 Key Value 仅在 Collection 时有值。
			// 当 this.Key == null && other.Key != null 在 Name 相同的情况下是不可能发生的。
			if (key != null) {
				if (!key.isCompatible(parent + ".key", other.key, context, bean -> {
					keyName = bean.name;
					key = bean;
				}, updateVariable)) {
					res = false;
				}
			} else if (other.key != null)
				throw new IllegalStateException("(this.Key == null && other.Key != null) Impossible!");

			if (value != null) {
				if (!value.isCompatible(parent + ".value", other.value, context, bean -> {
					valueName = bean.name;
					value = bean;
				}, updateVariable)) {
					res = false;
				}
			} else if (other.value != null)
				throw new IllegalStateException("(this.Value == null && other.Value != null) Impossible!");

			return res;
		}

		@Override
		public void decode(IByteBuffer bb) {
			name = bb.ReadString();
			keyName = bb.ReadString();
			valueName = bb.ReadString();
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteString(name);
			bb.WriteString(keyName);
			bb.WriteString(valueName);
		}

		public void compile(Schemas s) {
			key = s.compile(keyName, "", "");
			if (key != null && key instanceof Bean)
				((Bean)key).keyRefCount++;

			value = s.compile(valueName, "", "");
			if (value != null && name.equals("set") && value instanceof Bean)
				((Bean)value).keyRefCount++;
		}

		public String toSqlType(boolean isKey, DatabaseRelationalMapping mapping) {
			var sqlType = mapping.getSqlTypeMap().get(name);
			if (sqlType == null && !isKey && name.equals("decimal"))
				sqlType = mapping.getDecimalValueSqlType();
			if (sqlType == null)
				throw new UnsupportedOperationException("unknown sql type=" + name);
			if (name.equals("string") && isKey)
				return mapping.getKeyStringType();
			return sqlType;
		}

		public static String toColumnName(ArrayList<String> varNames) {
			var sb = new StringBuilder();
			sb.append(varNames.getFirst());
			for (int i = 1; i < varNames.size(); ++i)
				sb.append('_').append(varNames.get(i));
			return sb.toString();
		}

		public static String toColumnName(ArrayList<String> varNames, String lastName) {
			var sb = new StringBuilder();
			sb.append(varNames.getFirst());
			for (int i = 1; i < varNames.size(); ++i)
				sb.append('_').append(varNames.get(i));
			sb.append('_').append(lastName);
			return sb.toString();
		}

		public static int [] toVarIds(ArrayList<Integer> varIds, int lastId) {
			var ids = new int[varIds.size() + 1];
			for (var i = 0; i < varIds.size(); ++i)
				ids[i] = varIds.get(i);
			ids[ids.length - 1] = lastId;
			return ids;
		}

		public void buildRelationalColumns(boolean isKey, Variable variable,
										   ArrayList<String> varNames, ArrayList<Integer> varIds,
										   ArrayList<Column> columns, DatabaseRelationalMapping mapping) {
			switch (name) {
			case "vector2":
			case "vector2int":
				// int or float 由toSqlType的结果区分，其他都一样。
				columns.add(new Column(toColumnName(varNames, "x"), toVarIds(varIds, 1), variable, toSqlType(isKey, mapping)));
				columns.add(new Column(toColumnName(varNames, "y"), toVarIds(varIds, 2), variable, toSqlType(isKey, mapping)));
				break;
			case "vector3":
			case "vector3int":
				// int or float 由toSqlType的结果区分，其他都一样。
				columns.add(new Column(toColumnName(varNames, "x"), toVarIds(varIds, 1), variable, toSqlType(isKey, mapping)));
				columns.add(new Column(toColumnName(varNames, "y"), toVarIds(varIds, 2), variable, toSqlType(isKey, mapping)));
				columns.add(new Column(toColumnName(varNames, "z"), toVarIds(varIds, 3), variable, toSqlType(isKey, mapping)));
				break;
			case "vector4":
			case "quaternion":
				columns.add(new Column(toColumnName(varNames, "x"), toVarIds(varIds, 1), variable, toSqlType(isKey, mapping)));
				columns.add(new Column(toColumnName(varNames, "y"), toVarIds(varIds, 2), variable, toSqlType(isKey, mapping)));
				columns.add(new Column(toColumnName(varNames, "z"), toVarIds(varIds, 3), variable, toSqlType(isKey, mapping)));
				columns.add(new Column(toColumnName(varNames, "w"), toVarIds(varIds, 4), variable, toSqlType(isKey, mapping)));
				break;

			default:
				var ids = new int[varIds.size()];
				for (var i = 0; i < varIds.size(); ++i)
					ids[i] = varIds.get(i);
				columns.add(new Column(toColumnName(varNames), ids, variable, toSqlType(isKey, mapping)));
				break;
			}
		}
	}

	public static class Variable implements Serializable {
		public int id;
		public String name = "";
		public String typeName = "";
		public String keyName = "";
		public String valueName = "";
		public transient @Nullable Type type;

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

		public void compile(Schemas s) {
			type = s.compile(typeName, keyName, valueName);
		}

		private Type requireType() {
			var t = type;
			if (t == null)
				throw new IllegalStateException("Schemas.Variable type is not compiled: " + name + " (" + typeName + ")");
			return t;
		}

		public boolean isCompatible(String parent, Variable other, Context context) {
			boolean res = true;
			// dynamic 兼容检查。
			boolean dynamic = typeName.equals("dynamic") || valueName.equals("dynamic");
			boolean wasDynamic = other.typeName.equals("dynamic") || other.valueName.equals("dynamic");
			if (dynamic || wasDynamic) {
				if (dynamic != wasDynamic) {
					logger.error("dynamic cannot changed! bean={}, var={}", parent, name);
					res = false;
				} else {
					for (var oldIt = other.dynamicBeans.iterator(); oldIt.moveToNext(); ) {
						var newV = dynamicBeans.get(oldIt.key());
						if (newV == null) {
							logger.error("dynamic beans cannot remove! bean={}, var={}, removed={}",
									parent, name, oldIt.value());
							res = false;
						} else if (!newV.equals(oldIt.value())) {
							logger.error("dynamic beans mapping cannot change! bean={}, var={}, change={}->{}",
									parent, name, oldIt.value(), newV);
							res = false;
						}
					}
				}
			}

			return requireType().isCompatible(parent + '.' + name, other.type, context, bean -> {
				typeName = bean.name;
				type = bean;
			}, bean -> {
				var t = requireType();
				keyName = t.keyName;
				valueName = t.valueName;
			}) && res;
		}

		public final void update() {
			var t = requireType();
			keyName = t.keyName;
			valueName = t.valueName;
		}
	}

	public static class Bean extends Type {
		private final ConcurrentHashMap<Integer, Variable> variables = new ConcurrentHashMap<>();
		private boolean isBeanKey;
		private transient int keyRefCount;
		private final ConcurrentHashMap<Integer, Variable> deletedVars = new ConcurrentHashMap<>();

		public final ConcurrentHashMap<Integer, Variable> getVariables() {
			return variables;
		}

		public final int getKeyRefCount() {
			return keyRefCount;
		}

		public final void setKeyRefCount(int value) {
			keyRefCount = value;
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

		/**
		 * var可能增加，也可能删除，所以兼容仅判断var.id相同的。
		 * 并且和谁比较谁没有关系。
		 *
		 * @param other another Type
		 * @return true: compatible
		 */
		@Override
		public boolean isCompatible(String parent, @Nullable Type other, Context context,
									@Nullable Consumer<Bean> update, @Nullable Consumer<Bean> updateVariable) {
			// 按本次比较上下文去重，避免失败结果跨次污染重试。
			if (other == null) {
				logger.error("other is null. parent={}, bean={}", parent, getName());
				return false;
			}

			if (!(other instanceof Bean beanOther)) {
				logger.error("other is not Bean. parent={}, bean={}, other={}",
						parent, getName(), other.getClass().getName());
				return false;
			}

			var result = context.getCheckResult(beanOther, this);
			if (result != null) {
				result.addUpdate(update, updateVariable);
				return true;
			}
			result = new CheckResult(); // result在后面可能被更新。
			result.setBean(this);
			context.addCheckResult(beanOther, this, result);

			boolean res = true;

			var config = context.getConfig();
			if (config == null)
				throw new IllegalStateException("Schemas.Context config is not set");
			// 先检查是不是反悔
			for (var vOldDeleted : beanOther.deletedVars.values()) {
				var vThis = variables.get(vOldDeleted.id);
				if (vThis != null) {
					if (config.getAllowSchemasReuseVariableIdWithSameType()
							&& vThis.isCompatible(getName(), vOldDeleted, context)) {
						// 反悔
						logger.info("Regret Success. Variable={}.{}", getName(), vThis.name);
						continue;
					}
					logger.error("Not Compatible. Variable={}.{} Can Not Reuse Deleted Variable.Id",
							getName(), vThis.name);
					res = false;
				} else {
					deletedVars.put(vOldDeleted.id, vOldDeleted);
				}
			}
			// 遍历当前变量，进行兼容检查。
			for (var e : beanOther.variables.entrySet()) {
				var vOther = e.getValue();
				var vThis = variables.get(vOther.id);
				if (vThis != null) {
					if (!vThis.isCompatible(getName(), vOther, context)) {
						// 正常比较。
						logger.error("Not Compatible Variable={}.{} Can Not Reuse Deleted Variable.Id",
								getName(), vThis.name);
						res = false;
					}
				} else {
					// vThis == null 表示新删除的。
					deletedVars.put(vOther.id, vOther);
				}
			}
			// 限制beankey的var只能增加，不能减少。
			// 如果发生了Bean和BeanKey改变，忽略这个检查。
			// 如果没有被真正当作Key，忽略这个检查。
			if (isBeanKey && getKeyRefCount() > 0 && beanOther.isBeanKey && beanOther.getKeyRefCount() > 0) {
				if (variables.size() < beanOther.variables.size()) {
					logger.error("Not Compatible. beankey={} Variables.Count < DB.Variables.Count, Must Be Reduced",
							getName());
					res = false;
				}
				for (var e : beanOther.getVariables().entrySet()) {
					var vOther = e.getValue();
					if (!getVariables().containsKey(vOther.id)) {
						// 被当作Key以后就不能再删除变量了。
						logger.error("Not Compatible. beankey={} variable={}({}) Not Exist",
								getName(), vOther.name, vOther.id);
						res = false;
					}
				}
			}

			return res;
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

		@Override
		public void compile(Schemas s) {
			for (var v : getVariables().values())
				v.compile(s);
			for (var v : getDeletedVars().values())
				v.compile(s);
		}

		public final void addVariable(Variable var) {
			getVariables().put(var.id, var);
		}

		@Override
		public void buildRelationalColumns(boolean isKey,
										   Variable variable,
										   ArrayList<String> varNames,
										   ArrayList<Integer> varIds,
										   ArrayList<Column> columns,
										   DatabaseRelationalMapping mapping) {
			for (var e : variables.entrySet()) {
				var value = e.getValue();
				varNames.add(value.name);
				varIds.add(value.id);
				value.requireType().buildRelationalColumns(isKey, value, varNames, varIds, columns, mapping);
				varIds.removeLast();
				varNames.removeLast();
			}
		}
	}

	public static class Table implements Serializable {
		public String name = ""; // FullName, sample: demo_Module1_Table1
		public String keyName = "";
		public String valueName = "";
		public int version;
		public transient @Nullable Type keyType;
		public transient @Nullable Type valueType;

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

		private Type requireKeyType() {
			var t = keyType;
			if (t == null)
				throw new IllegalStateException("Schemas.Table keyType is not compiled: " + name);
			return t;
		}

		private Type requireValueType() {
			var t = valueType;
			if (t == null)
				throw new IllegalStateException("Schemas.Table valueType is not compiled: " + name);
			return t;
		}

		public boolean isCompatible(Table other, Context context) {
			if (!name.equals(other.name)) {
				logger.error("table name is not matched: {} -> {}", other.name, name);
				return false;
			}

			boolean res = requireKeyType().isCompatible(name, other.keyType, context, bean -> {
				keyName = bean.name;
				keyType = bean;
			}, null);
			return requireValueType().isCompatible(name, other.valueType, context, bean -> {
				valueName = bean.name;
				valueType = bean;
			}, null) && res;
		}

		public void compile(Schemas s) {
			keyType = s.compile(keyName, "", "");
			if (keyType instanceof Bean bean) {
				bean.keyRefCount++;
			}
			valueType = s.compile(valueName, "", "");
		}

		public String buildRelationalColumns(ArrayList<Column> columns, DatabaseRelationalMapping mapping) {
			String keyColumns;

			var keyT = requireKeyType();
			// 构造一个虚拟变量。Column需要用到。
			var varKey = new Variable();
			varKey.name = "__key";
			varKey.id = 1; // 这里用"1"，因为关系表Table(Key,Value)，需要加一级虚拟Bean，只要保证这一级varId不重复即可，见后面的"2"。
			varKey.typeName = keyT.name;
			varKey.type = keyT;
			if (keyT instanceof Bean) {
				// 肯定是BeanKey。
				var varNames = new ArrayList<String>();
				varNames.add(varKey.name);
				var varIds = new ArrayList<Integer>();
				varIds.add(varKey.id);
				keyT.buildRelationalColumns(true, varKey, varNames, varIds, columns, mapping);
				columns.sort(new ColumnComparator());
				var sb = new StringBuilder();
				for (var column : columns) {
					if (!sb.isEmpty())
						sb.append(",");
					sb.append(column.name);
				}
				keyColumns = sb.toString();
			} else {
				keyColumns = varKey.name;
				var varIds = new int[]{varKey.id};
				columns.add(new Column(varKey.name, varIds, varKey, keyT.toSqlType(true, mapping)));
			}
			var varNames = new ArrayList<String>();
			var varIds = new ArrayList<Integer>();
			varIds.add(2); // 这里用"2"，因为关系表Table(Key,Value)，需要加一级虚拟Bean，只要保证这一级varId不重复即可，见上面的"1"。
			// 【注意】valueType 肯定是Bean，下面调用的参数”Variable varKey“并不会被用到，这里用它是为了避免@NotNull警告。
			requireValueType().buildRelationalColumns(false, varKey, varNames, varIds, columns, mapping);

			// 构建好就排序，不能再diff的时候排序，有可能diff不会被调用。
			var comparator = new ColumnComparator();
			columns.sort(comparator);

			// 提前检测 '_' 拼接路径导致的列名冲突；不改分隔符以兼容既有部署的物理列名。
			for (var i = 1; i < columns.size(); i++) {
				for (var j = 0; j < i; j++) {
					if (columns.get(i).name.equals(columns.get(j).name))
						throw new IllegalStateException(Str.format(
								"buildRelationalColumns duplicate column name '{}': varIds {} vs {}",
								columns.get(i).name,
								Arrays.toString(columns.get(i).varIds),
								Arrays.toString(columns.get(j).varIds)));
				}
			}

			return keyColumns;
		}
	}

	public final ConcurrentHashMap<String, Table> tables = new ConcurrentHashMap<>();
	public final ConcurrentHashMap<String, Bean> beans = new ConcurrentHashMap<>();
	private transient final ConcurrentHashMap<String, Type> basicTypes = new ConcurrentHashMap<>();
	private long appVersion;

	public long getAppVersion() {
		return appVersion;
	}

	public void setAppVersion(long version) {
		appVersion = version;
	}

	/** 检查兼容性并在新表打开前备份版本号变更的表。 */
	public void checkCompatible(@Nullable Schemas other, Application app) throws Exception {
		var renames = new ArrayList<KVNotNull<Table, Table>>();
		var context = prepareCompatibility(other, app, renames);
		// 备份必须等全部兼容检查通过后执行，成功后才能更新模式上下文。
		// 中断后重启的重跑由各后端 renameTable 的幂等性兜底。
		for (var rename : renames) {
			var name = rename.getKey().name;
			var table = app.getTable(name);
			if (table != null && table.isMemory())
				continue; // Memory 表的本地库在兼容性检查之前已重建。
			var db = app.getDatabase(app.getConfig().getTableConf(name).getDatabaseName());
			db.renameTable(name, "zeze_backup_" + name + "_" + rename.getValue().version);
		}
		context.update();
	}

	// CAS 冲突后发布阶段可能重检兼容性，此时替换表已打开，不再执行重命名备份。
	void checkCompatibleForPublish(@Nullable Schemas other,
								   Application app) {
		prepareCompatibility(other, app, null).update();
	}

	private Context prepareCompatibility(@Nullable Schemas other, Application app,
										 @Nullable ArrayList<KVNotNull<Table, Table>> renames) {
		var context = new Context();
		if (other == null)
			return context;
		{
			context.setCurrent(this);
			context.setPrevious(other);
			context.setConfig(app.getConfig());
		}

		boolean res = true;
		for (var table : tables.values()) {
			var otherTable = other.tables.get(table.name);
			if (otherTable != null) {
				// 限制一下：版本号必须递增。
				if (table.version < otherTable.version)
					throw new IllegalStateException("table version less than current version");
				// 版本发生了变更：一般意味着不兼容修改，此时renameTable。延迟到检查全部通过后执行。
				if (table.version > otherTable.version) {
					if (!table.name.equals(otherTable.name))
						throw new IllegalStateException(Str.format("table name is not matched {} -> {}", table.name, otherTable.name));
					if (renames != null)
						renames.add(KVNotNull.create(table, otherTable));
				}
				// 继续Table的类型的兼容检查。
				if (!table.isCompatible(otherTable, context)) {
					logger.error("Not Compatible Table={}", table.name);
					res = false;
				}
			}
		}
		// bean的dynamicBeans兼容检查时，没有递归进去，这里的引用可能有循环，所以单独对所有的bean再执行一遍兼容检查。
		for (var bean : beans.values()) {
			var oldBean = other.beans.get(bean.name);
			if (oldBean != null && !bean.isCompatible("", oldBean, context, null, null)) {
				logger.error("Not Compatible Bean={}", bean.name);
				res = false;
			}
		}
		if (!res)
			throw new IllegalStateException("Found Incompatible Table or Bean! Fix them or Clear DB");

		return context;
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

	public void compile() {
		for (var table : tables.values())
			table.compile(this);
		for (var bean : beans.values())
			bean.compile(this);

		// 编译完全部字段后，从实际用作键的 BeanKey 沿有效字段传递键约束。
		var keys = new ArrayDeque<Bean>();
		for (var bean : beans.values()) {
			if (bean.isBeanKey && bean.keyRefCount > 0)
				keys.add(bean);
		}
		while (!keys.isEmpty()) {
			for (var field : keys.remove().variables.values()) {
				if (field.type instanceof Bean nested && nested.isBeanKey && nested.keyRefCount == 0) {
					nested.keyRefCount = 1;
					keys.add(nested);
				}
			}
		}
	}

	public @Nullable Type compile(@Nullable String type, String key, String value) {
		if (type == null || type.isEmpty())
			return null;

		var beanExist = beans.get(type);
		if (beanExist != null)
			return beanExist;

		var fullTypeName = type + ":" + key + ":" + value;

		// 除了Bean，其他基本类型和容器类型都动态创建。
		var typeExist = basicTypes.get(fullTypeName);
		if (typeExist != null)
			return typeExist;

		var n = new Type();
		{
			n.name = type;
			n.keyName = key;
			n.valueName = value;
		}
		basicTypes.put(fullTypeName, n);
		n.compile(this); // 容器需要编译。
		return n;
	}

	private static final ThreadLocal<Schemas> scope = new ThreadLocal<>();
	private volatile Map<DynamicDef, Schema.Index> extensions = Map.of();
	private final HashMap<String, Schema.Definition> extensionDefinitions = new HashMap<>();
	private final HashMap<String, Bean> assembledBeans = new HashMap<>();
	private final HashMap<String, Table> assembledTables = new HashMap<>();

	public Schemas() {
	}

	protected Schemas(List<ExtensionDef> definitions) {
		registerExtensions(definitions);
	}

	public static @Nullable Schemas current() {
		var txn = Transaction.getCurrent();
		var proc = txn != null ? txn.getTopProcedure() : null;
		return proc != null ? proc.getZeze().getSchemas() : scope.get();
	}

	/** Explicit project scope for standalone codecs. A transaction always takes precedence. */
	public interface Scope extends AutoCloseable {
		@Override
		void close();
	}

	public final Scope enter() {
		var previous = scope.get();
		scope.set(this);
		return () -> {
			if (previous == null)
				scope.remove();
			else
				scope.set(previous);
		};
	}

	final Schema.Index index(DynamicDef target) {
		var index = extensions.get(target);
		return index != null ? index : target.base();
	}

	public final synchronized void registerExtensions(List<ExtensionDef> definitions) {
		var next = new IdentityHashMap<>(extensions);
		var names = new HashMap<>(extensionDefinitions);
		for (var extension : definitions) {
			var target = extension.target;
			if (names.computeIfAbsent(target.name(), ignored -> target) != target)
				throw new IllegalStateException("Conflicting dynamic definition " + target.name());
			if (!target.extensible())
				throw new IllegalArgumentException("Closed dynamic " + target.name());
			var candidate = extension.candidate;
			if (names.computeIfAbsent(candidate.name(), ignored -> candidate) != candidate)
				throw new IllegalStateException("Conflicting candidate definition " + candidate.name());
			var old = index(target);
			var updated = next.get(target);
			if (updated == null || updated == old) {
				updated = new Schema.Index(old);
				next.put(target, updated);
			}
			updated.add(target, candidate.typeId, candidate);
			if (candidate.bean != null)
				Zeze.Transaction.Bean.class.cast(candidate.bean.checked(candidate.typeId));
			if (candidate.data != null)
				Zeze.Transaction.Data.class.cast(candidate.data.checked(candidate.typeId));
		}
		extensionDefinitions.putAll(names);
		extensions = next;
	}

	public final synchronized void assemble(Iterable<? extends Zeze.Transaction.Table> registered) {
		var fresh = new Schemas();
		fresh.extensions = extensions;
		var graph = new Schema.Assembly(fresh, extensionDefinitions);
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
		basicTypes.clear();
		fresh.beans.values().forEach(this::addBean);
		fresh.tables.values().forEach(this::addTable);
		assembledBeans.putAll(fresh.beans);
		assembledTables.putAll(fresh.tables);
	}

	final synchronized Schemas forTable(String name, Schema.TableDef definition) {
		var pending = new Schemas();
		pending.extensions = extensions;
		pending.extensionDefinitions.putAll(extensionDefinitions);
		new Schema.Assembly(pending, extensionDefinitions).add(name, definition);
		return pending;
	}

	final synchronized void install(Schemas pending) {
		assembledTables.putAll(pending.tables);
		tables.putAll(pending.tables);
		pending.beans.forEach((name, bean) -> {
			if (beans.putIfAbsent(name, bean) == null)
				assembledBeans.put(name, bean);
		});
	}

	// Preserve only the reachable history of absent tables. Never install it in the active schema.
	void encodeForPublish(ByteBuffer output, @Nullable Schemas previous) {
		if (previous == null || tables.keySet().containsAll(previous.tables.keySet())) {
			encode(output);
			return;
		}
		var snapshot = new Schemas();
		snapshot.appVersion = appVersion;
		snapshot.tables.putAll(tables);
		snapshot.beans.putAll(beans);
		var pending = new ArrayDeque<String>();
		for (var old : previous.tables.values()) {
			if (snapshot.tables.putIfAbsent(old.name, old) == null) {
				pending.add(old.keyName);
				pending.add(old.valueName);
			}
		}
		while (!pending.isEmpty()) {
			var b = previous.beans.get(pending.remove());
			if (b == null || snapshot.beans.putIfAbsent(b.name, b) != null)
				continue;
			for (var vars : List.of(b.variables, b.deletedVars)) {
				for (var v : vars.values()) {
					pending.add(v.typeName);
					pending.addAll(Arrays.asList(v.keyName.split(",")));
					pending.add(v.valueName);
					for (var it = v.dynamicBeans.iterator(); it.moveToNext(); )
						pending.add(it.value());
				}
			}
		}
		snapshot.encode(output);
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
			this.variableTypeName = variable.requireType().name;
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

		private static KVNotNull<Integer, Integer> catType(String type) {
			return switch (type) {
				//@formatter:off
			case "bool","byte"->KVNotNull.create(0, 1); // bool<->byte
			case "short"->KVNotNull.create(0, 2); // byte->short->int->long->float->double
			case "int"->KVNotNull.create(0, 3);case "long"->KVNotNull.create(0, 4);case "float"->KVNotNull.create(0, 5);case "double"->KVNotNull.create(0, 6);case "string"->KVNotNull.create(1, 1); // string->binary
			case "binary"->KVNotNull.create(1, 2);case "vector2int","vector3int"->KVNotNull.create(2, 1); // 允许互转

			case "vector2","vector3","vector4","quaternion"->KVNotNull.create(3, 1); // 允许自由互转，返回同一个值即可。

			case "dynamic","list","array","set","map","sortedmap"->KVNotNull.create(4, 1); // 这几个类型不是都能互转的。他们的兼容性遵循ByteBuffer的要求，关系映射这里不做检查。
			case "gtable"->KVNotNull.create(5, 1); // 这几个类型不是都能互转的。他们的兼容性遵循ByteBuffer的要求，关系映射这里不做检查。
			case "decimal"->KVNotNull.create(6, 1); // 文本存储，逻辑类型只与 decimal 兼容。
			//@formatter:on
				default -> throw new UnsupportedOperationException("unknown type=" + type);
			};
		}

		// 检查兼容，并返回列是否需要change。
		private static boolean checkCompatibleAndChange(Column a, Column b) {
			var aType = catType(a.variableTypeName);
			var bType = catType(b.variableTypeName);
			if (!Objects.equals(aType.getKey(), bType.getKey()))
				throw new IllegalStateException("type change not compatible, cat!");
			if (aType.getValue() < bType.getValue())
				throw new IllegalStateException("type change not compatible, type!");

			// change detect
			if (!a.name.equals(b.name))
				return true;
			return !aType.getValue().equals(bType.getValue());
		}

		public void diff() {
			var comparator = new ColumnComparator();
			var itCur = current.iterator();
			var itPre = previous.iterator();
			if (itCur.hasNext() && itPre.hasNext()) {
				var eCur = itCur.next();
				var ePre = itPre.next();
				while (true) {
					var c = comparator.compare(eCur, ePre);
					if (c == 0) {
						if (checkCompatibleAndChange(eCur, ePre)) {
							eCur.change = ePre;
							change.add(eCur);
						}

						// fetch both
						if (itCur.hasNext() && itPre.hasNext()) {
							eCur = itCur.next();
							ePre = itPre.next();
							continue;
						}
						break;
					}
					if (c < 0) {
						add.add(eCur);
						if (!itCur.hasNext()) {
							remove.add(ePre);
							break;
						}
						eCur = itCur.next();
						continue;
					}
					remove.add(ePre);
					if (!itPre.hasNext()) {
						add.add(eCur);
						break;
					}
					ePre = itPre.next();
				}
			}
			while (itCur.hasNext()) {
				var eCur = itCur.next();
				add.add(eCur);
			}
			while (itPre.hasNext()) {
				var ePre = itPre.next();
				remove.add(ePre);
			}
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
