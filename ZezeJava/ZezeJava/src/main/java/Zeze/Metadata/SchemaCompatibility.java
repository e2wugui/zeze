package Zeze.Metadata;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import Zeze.Metadata.SchemaSnapshot.Bean;
import Zeze.Metadata.SchemaSnapshot.Field;
import org.jspecify.annotations.Nullable;

/** 一次升级只读两个输入。重试时从新读到的 V4 历史重新计算。 */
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
	private final Set<String> oldKeys;
	private final Set<String> newKeys;
	private final Set<Pair> visited = new HashSet<>();
	private final RemovedFields removed = new RemovedFields();
	private final History history;

	private SchemaCompatibility(SchemaSnapshot previous, SchemaSnapshot current, boolean allowReuse) {
		this.previous = previous;
		this.current = current;
		this.allowReuse = allowReuse;
		oldKeys = usedKeys(previous, null);
		history = new History(previous, current);
		newKeys = usedKeys(current, history);
	}

	/** 开表前校验全部变更及历史冲突，只返回备份计划。 */
	public static List<Backup> precheck(SchemaSnapshot previous, SchemaSnapshot current, boolean allowReuse) {
		return current.equals(previous) ? List.of() : new SchemaCompatibility(previous, current, allowReuse).validate();
	}

	public static Result check(@Nullable SchemaSnapshot previous, SchemaSnapshot current, boolean allowReuse) {
		if (previous == null)
			return new Result(current, List.of(), true);
		if (current.equals(previous))
			return new Result(current, List.of(), false);
		var comparison = new SchemaCompatibility(previous, current, allowReuse);
		var backups = comparison.validate();
		var merged = comparison.history.merge(comparison.removed);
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
			checkType(table.name() + ".key", old.keyName(), table.keyName());
			checkType(table.name() + ".value", old.valueName(), table.valueName());
		}
		// 同名定义也可能被手写表、暂时缺席的表或历史字段引用。
		for (var bean : current.beans().values()) {
			var old = previous.beans().get(bean.name());
			if (old != null)
				checkBean(old, bean);
		}
		return List.copyOf(backups);
	}

	private static IllegalStateException incompatible(String path, String reason) {
		return new IllegalStateException("Found Incompatible " + path + ": " + reason);
	}

	private static Set<String> usedKeys(SchemaSnapshot schemas, @Nullable History history) {
		var pending = new ArrayDeque<String>();
		for (var table : schemas.tables().values())
			pending.add(table.keyName());
		for (var bean : schemas.beans().values())
			enqueueContainerKeys(pending, bean);
		if (history != null) {
			for (var table : history.tables)
				pending.add(table.keyName());
			for (var bean : history.beans.values())
				enqueueContainerKeys(pending, bean);
		}
		var keys = new HashSet<String>();
		while (!pending.isEmpty()) {
			var name = pending.remove();
			var bean = schemas.beans().get(name);
			if (bean == null && history != null)
				bean = history.previous.beans().get(name);
			if (bean != null && keys.add(bean.name())) {
				for (var field : bean.fields().values())
					pending.add(field.typeName());
			}
		}
		return keys;
	}

	private static void enqueueContainerKeys(ArrayDeque<String> pending, Bean bean) {
		for (var field : bean.fields().values()) {
			if (!field.keyName().isEmpty())
				pending.addAll(List.of(field.keyName().split(",")));
			if (BuiltinType.SET.wireName.equals(field.typeName()))
				pending.add(field.valueName());
		}
	}

	private void checkType(String path, String old, String now) {
		var before = previous.beans().get(old);
		var after = current.beans().get(now);
		if (before != null && after != null)
			checkBean(before, after);
		else if (before != after || !isTypeNameCompatible(old, now))
			throw incompatible(path, old + " -> " + now);
	}

	private void checkBean(Bean old, Bean now) {
		if (!visited.add(new Pair(old.name(), now.name())))
			return;
		// 先按实际表、容器和嵌套引用确定用途，不能因新声明去掉 BeanKey 标记而丢失保护。
		boolean key = oldKeys.contains(old.name()) && newKeys.contains(now.name());
		if (key && old.isBeanKey() != now.isBeanKey())
			throw incompatible(now.name(), "key bean kind changed");
		for (var field : old.deletedFields().values()) {
			var restored = now.fields().get(field.id());
			if (restored != null) {
				if (!allowReuse)
					throw incompatible(now.name(), "reuse of deleted field " + field.id());
				checkField(now.name(), field, restored);
			} else
				removed.remember(now, field);
		}
		for (var field : old.fields().values()) {
			var next = now.fields().get(field.id());
			if (next != null)
				checkField(now.name(), field, next);
			else if (key)
				throw incompatible(now.name(), "removed key field " + field.id());
			else
				removed.remember(now, field);
		}
	}

	private static final class RemovedFields {
		private final Map<String, Map<Integer, Field>> byBean = new HashMap<>();

		// 多个旧 Bean 可能合并到同一新类型。备份前就要发现同一字段的历史冲突。
		void remember(Bean now, Field field) {
			var existing = now.deletedFields().get(field.id());
			if (existing == null)
				existing = byBean.computeIfAbsent(now.name(), ignored -> new HashMap<>()).putIfAbsent(field.id(), field);
			if (existing != null && !existing.equals(field))
				throw incompatible(now.name(), "conflicting history for field " + field.id());
		}

		boolean isEmpty() {
			return byBean.isEmpty();
		}

		void applyTo(SchemaSnapshot.Builder result) {
			byBean.forEach((name, fields) -> {
				var bean = result.beans.get(name);
				var deleted = new ArrayList<>(bean.deletedFields().values());
				deleted.addAll(fields.values());
				result.beans.put(name, new Bean(name, bean.isBeanKey(), bean.fields().values(), deleted));
			});
		}
	}

	private void checkField(String owner, Field old, Field now) {
		var path = owner + "." + now.name() + "[" + now.id() + "]";
		checkType(path, old.typeName(), now.typeName());
		if (!old.keyName().isEmpty() || !now.keyName().isEmpty()) {
			var before = old.keyName().split(",", -1);
			var after = now.keyName().split(",", -1);
			if (before.length != after.length)
				throw incompatible(path, "key count changed");
			for (int i = 0; i < before.length; ++i)
				checkType(path + ".key" + i, before[i], after[i]);
		}
		checkType(path + ".value", old.valueName(), now.valueName());
		for (var it : old.dynamicBeans().entrySet()) {
			var name = now.dynamicBeans().get(it.getKey());
			if (!it.getValue().equals(name))
				throw incompatible(path, "dynamic " + it.getKey() + " " + it.getValue() + " -> " + name);
			checkType(path + ".dynamic[" + it.getKey() + "]", it.getValue(), name);
		}
	}

	private static final class History {
		private final SchemaSnapshot previous;
		private final SchemaSnapshot current;
		private final List<SchemaSnapshot.Table> tables = new ArrayList<>();
		private final Map<String, Bean> beans = new HashMap<>();

		// 预检只从缺席表出发，避免已移除的容器继续限制本次的 Key 变更。
		History(SchemaSnapshot previous, SchemaSnapshot current) {
			this.previous = previous;
			this.current = current;
			var pending = new ArrayDeque<String>();
			for (var table : previous.tables().values()) {
				if (!current.tables().containsKey(table.name())) {
					tables.add(table);
					pending.add(table.keyName());
					pending.add(table.valueName());
				}
			}
			collectDependencies(pending);
		}

		private void collectDependencies(ArrayDeque<String> pending) {
			while (!pending.isEmpty()) {
				var name = pending.remove();
				var old = previous.beans().get(name);
				if (old != null && !current.beans().containsKey(name) && beans.putIfAbsent(name, old) == null)
					enqueueReferences(pending, old);
			}
		}

		SchemaSnapshot merge(RemovedFields removed) {
			if (removed.isEmpty() && tables.isEmpty()
					&& current.beans().keySet().containsAll(previous.beans().keySet()))
				return current;
			var result = current.toBuilder();
			tables.forEach(result::addTable);
			removed.applyTo(result);
			// 发布时再补齐当前定义和删除字段引用的旧 Bean，已遍历的缺席表依赖可直接复用。
			var pending = new ArrayDeque<String>();
			for (var bean : result.beans.values())
				enqueueReferences(pending, bean);
			collectDependencies(pending);
			beans.values().forEach(result::addBean);
			return result.build();
		}
	}

	private static void enqueueReferences(ArrayDeque<String> pending, Bean bean) {
		for (var fields : List.of(bean.fields(), bean.deletedFields())) {
			for (var field : fields.values()) {
				pending.add(field.typeName());
				if (!field.keyName().isEmpty())
					pending.addAll(List.of(field.keyName().split(",")));
				pending.add(field.valueName());
				pending.addAll(field.dynamicBeans().values());
			}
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
