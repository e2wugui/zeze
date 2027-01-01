package Zeze.Metadata;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import Zeze.Metadata.SchemaSnapshot.Bean;
import Zeze.Metadata.SchemaSnapshot.Field;
import org.jspecify.annotations.Nullable;

/**
 * 持久化元数据兼容性检查与历史快照合并。一次升级只读两个输入，重试时从新读到的 V4 历史重新计算。
 *
 * <p>兼容规则总览：
 * <ul>
 *   <li><b>版本门控</b>：当 {@code current.appVersion < previous.appVersion}（无符号比较）时视为旧版回滚，
 *       不覆盖库内高版本元数据、不备份、不执行关系表 DDL；仅当当前使用的每张表及可达 Bean 的活动结构与
 *       {@code previous} 完全一致（纯代码回滚，忽略历史 {@code deletedFields} 与库内多出的缺席表）时允许启动，
 *       任何结构差异均拒绝启动。</li>
 *   <li><b>表级演进</b>：表版本只允许不变或递增（递增触发物理表备份），禁止回退；当前未注册的缺席表及其可达依赖
 *       保留在发布快照内，恢复声明时继续受历史约束。</li>
 *   <li><b>字段级演进</b>：按字段 ID 匹配；已删除字段记入 {@code deletedFields}，默认禁止复用已删 ID，开启
 *       {@code allowReuseVariableIdWithSameType} 后允许按兼容类型恢复。</li>
 *   <li><b>Key 角色保护</b>：承担表主键、Map/SortedMap/GTable 键、Set 元素以及上述嵌套字段（含缺席表仍在引用的 Key）
 *       的 Bean 禁止删除字段、禁止变更 {@code isBeanKey} 标记；仅作普通值使用的 BeanKey 遵循值字段规则。</li>
 *   <li><b>类型与 Bean 演进</b>：同兼容组内置类型可互转（数值组、字节组、向量组、list/array、map/sortedmap 等），
 *       普通 Bean 字段允许改名只要新旧结构兼容；关系映射额外按 {@link RelationalSchema} 的 SQL 类型族与单向扩宽约束校验。</li>
 *   <li><b>动态字段护栏</b>：按字段上的 {@code wireId -> Bean} 映射校验，已存在的 {@code wireId} 不得删除，且不得
 *       改映射到不同类名（防止封闭 dynamic 手工编号被误复用给碰巧结构兼容的 Bean），并递归校验候选 Bean 的结构兼容。</li>
 * </ul>
 */
public final class SchemaCompatibility {
	public record Backup(String tableName, int previousVersion) {
	}

	public record Result(SchemaSnapshot snapshot, List<Backup> backups, boolean changed) {
	}

	private record Pair(String old, String now) {
	}

	private final SchemaSnapshot previous;
	private final SchemaSnapshot current;
	private final boolean allowReuse;
	private final Set<String> absentKeys;
	private final Set<Pair> visited = new HashSet<>();
	private final Set<Pair> visitedKey = new HashSet<>();
	private final SchemaHistory history;

	private SchemaCompatibility(SchemaSnapshot previous, SchemaSnapshot current, boolean allowReuse) {
		this.previous = previous;
		this.current = current;
		this.allowReuse = allowReuse;
		history = new SchemaHistory(previous, current);
		absentKeys = absentKeys();
	}

	/** 无符号比较应用版本，判断当前快照是否早于历史快照。 */
	public static boolean isOlderAppVersion(SchemaSnapshot current, @Nullable SchemaSnapshot previous) {
		return previous != null && Long.compareUnsigned(current.appVersion(), previous.appVersion()) < 0;
	}

	/**
	 * 旧版应用回滚校验：仅允许当前使用的表及可达 Bean 的活动结构与高版本快照完全一致
	 * （忽略历史 {@code deletedFields} 与高版本多出的缺席表），否则拒绝启动以防静默丢字段或 SQL 列错位。
	 */
	public static void verifyRollback(SchemaSnapshot previous, SchemaSnapshot current) {
		for (var table : current.tables().values()) {
			var old = previous.tables().get(table.name());
			if (old == null)
				throw incompatible(table.name(), "older app version cannot open table absent in newer schema");
			if (!table.equals(old))
				throw incompatible(table.name(), "older app version table schema differs from newer schema");
		}
		for (var bean : current.beans().values()) {
			var old = previous.beans().get(bean.name());
			if (old == null)
				throw incompatible(bean.name(), "older app version cannot use bean absent in newer schema");
			if (old.isBeanKey() != bean.isBeanKey() || !old.fields().equals(bean.fields()))
				throw incompatible(bean.name(), "older app version bean schema differs from newer schema");
		}
	}

	/** 开表前校验全部变更及历史冲突，只返回备份计划。 */
	public static List<Backup> precheck(SchemaSnapshot previous, SchemaSnapshot current, boolean allowReuse) {
		return current.equals(previous) ? List.of() : new SchemaCompatibility(previous, current, allowReuse).validate();
	}

	/** 发布前按最新数据库快照重新校验，并合并需要保留的历史。 */
	public static Result checkAndMerge(@Nullable SchemaSnapshot previous, SchemaSnapshot current, boolean allowReuse) {
		if (previous == null)
			return new Result(current, List.of(), true);
		if (current.equals(previous))
			return new Result(current, List.of(), false);
		var comparison = new SchemaCompatibility(previous, current, allowReuse);
		var backups = comparison.validate();
		var merged = comparison.history.merge();
		return new Result(merged, backups, merged == current || !merged.equals(previous));
	}

	private List<Backup> validate() {
		var backups = new ArrayList<Backup>();
		for (var table : current.tables().values()) {
			var old = previous.tables().get(table.name());
			if (old == null)
				continue;
			if (table.version() < old.version())
				throw incompatible(table.name(), "table version decreased");
			if (table.version() > old.version())
				backups.add(new Backup(table.name(), old.version()));
			checkType(table.name() + ".key", old.keyName(), table.keyName(), true);
			checkType(table.name() + ".value", old.valueName(), table.valueName(), false);
		}
		// 同名定义也可能被手写表、暂时缺席的表或历史字段引用。
		for (var bean : current.beans().values()) {
			var old = previous.beans().get(bean.name());
			if (old != null)
				checkBean(old, bean, false);
		}
		return List.copyOf(backups);
	}

	private static IllegalStateException incompatible(String path, String reason) {
		return new IllegalStateException("Found Incompatible " + path + ": " + reason);
	}

	private Set<String> absentKeys() {
		var pending = new ArrayDeque<String>();
		for (var table : history.absentTables())
			pending.add(table.keyName());
		for (var bean : history.retainedBeans())
			enqueueContainerKeys(pending, bean);
		if (pending.isEmpty())
			return Set.of();
		var keys = new HashSet<String>();
		while (!pending.isEmpty()) {
			var name = pending.remove();
			var bean = previous.beans().get(name);
			if (bean != null && keys.add(bean.name())) {
				for (var field : bean.fields().values())
					pending.add(field.typeName());
			}
		}
		return keys;
	}

	private static void enqueueContainerKeys(ArrayDeque<String> pending, Bean bean) {
		for (var field : bean.fields().values()) {
			pending.addAll(field.keyNames());
			if (BuiltinType.SET.wireName.equals(field.typeName()))
				pending.add(field.valueName());
		}
	}

	private void checkType(String path, String old, String now, boolean asKey) {
		var before = previous.beans().get(old);
		var after = current.beans().get(now);
		if (before != null && after != null)
			checkBean(before, after, asKey);
		else if (before != after || !isTypeNameCompatible(old, now))
			throw incompatible(path, old + " -> " + now);
	}

	private void checkBean(Bean old, Bean now, boolean asKey) {
		// 先按当前遍历边与缺席表引用确定用途，不能因新声明去掉 BeanKey 标记或恢复历史容器而丢失保护。
		boolean key = asKey || old.name().equals(now.name()) && absentKeys.contains(old.name());
		var pair = new Pair(old.name(), now.name());
		if (key) {
			if (!visitedKey.add(pair))
				return;
			visited.add(pair);
		} else if (!visited.add(pair)) {
			return;
		}
		if (key && old.isBeanKey() != now.isBeanKey())
			throw incompatible(now.name(), "key bean kind changed");
		for (var field : old.deletedFields().values()) {
			var restored = now.fields().get(field.id());
			if (restored != null) {
				if (!allowReuse)
					throw incompatible(now.name(), "reuse of deleted field " + field.id());
				checkField(now.name(), field, restored, key);
			} else
				history.rememberDeletedField(now, field);
		}
		for (var field : old.fields().values()) {
			var next = now.fields().get(field.id());
			if (next != null)
				checkField(now.name(), field, next, key);
			else if (key)
				throw incompatible(now.name(), "removed key field " + field.id());
			else
				history.rememberDeletedField(now, field);
		}
	}

	private void checkField(String owner, Field old, Field now, boolean asKey) {
		var path = owner + "." + now.name() + "[" + now.id() + "]";
		checkType(path, old.typeName(), now.typeName(), asKey);
		var beforeKeys = old.keyNames();
		var afterKeys = now.keyNames();
		if (!beforeKeys.isEmpty() || !afterKeys.isEmpty()) {
			if (beforeKeys.size() != afterKeys.size())
				throw incompatible(path, "key count changed");
			for (int i = 0; i < beforeKeys.size(); ++i)
				checkType(path + ".key" + i, beforeKeys.get(i), afterKeys.get(i), true);
		}
		checkType(path + ".value", old.valueName(), now.valueName(), BuiltinType.SET.wireName.equals(old.typeName()));
		for (var it : old.dynamicBeans().entrySet()) {
			var name = now.dynamicBeans().get(it.getKey());
			if (!it.getValue().equals(name))
				throw incompatible(path, "dynamic " + it.getKey() + " " + it.getValue() + " -> " + name);
			checkType(path + ".dynamic[" + it.getKey() + "]", it.getValue(), name, false);
		}
	}

	private static boolean isTypeNameCompatible(String typeName0, String typeName1) {
		if (typeName0.equals(typeName1))
			return true;
		var t0 = BuiltinType.find(typeName0);
		var t1 = BuiltinType.find(typeName1);
		return t0 != null && t1 != null && t0.compatGroup == t1.compatGroup;
	}
}
