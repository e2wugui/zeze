package Zeze.Metadata;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import Zeze.Metadata.Schemas.Bean;
import Zeze.Metadata.Schemas.Variable;
import Zeze.Serialize.ByteBuffer;
import org.jspecify.annotations.Nullable;

/** 一次升级只读两个输入。重试时从新读到的 V4 历史重新计算。 */
public final class SchemaCompatibility {
	public record Backup(String tableName, int previousVersion) {
	}

	public record Result(Schemas snapshot, List<Backup> backups) {
	}

	private record Pair(Bean old, Bean now) {
	}

	private final Schemas previous;
	private final Schemas current;
	private final boolean allowReuse;
	private final Set<String> oldKeys;
	private final Set<String> newKeys;
	private final Set<Pair> visited = new HashSet<>();
	private final Map<String, Map<Integer, Variable>> removed = new HashMap<>();

	private SchemaCompatibility(Schemas previous, Schemas current, boolean allowReuse) {
		this.previous = previous;
		this.current = current;
		this.allowReuse = allowReuse;
		oldKeys = usedKeys(previous, null);
		newKeys = usedKeys(current, previous);
	}

	/** 开表前校验全部变更及历史冲突，只返回备份计划。 */
	public static List<Backup> precheck(Schemas previous, Schemas current, boolean allowReuse) {
		return new SchemaCompatibility(previous, current, allowReuse).validate();
	}

	public static Result check(@Nullable Schemas previous, Schemas current, boolean allowReuse) {
		var comparison = new SchemaCompatibility(previous != null ? previous : new Schemas(), current, allowReuse);
		var backups = comparison.validate();
		return new Result(comparison.mergeHistory(), backups);
	}

	private List<Backup> validate() {
		var backups = new ArrayList<Backup>();
		for (var table : current.tables.values()) {
			var old = previous.tables.get(table.name);
			if (old == null)
				continue;
			if (table.version < old.version)
				throw incompatible(table.name, "table version decreased");
			if (table.version > old.version)
				backups.add(new Backup(table.name, old.version));
			checkType(table.name + ".key", old.keyName, table.keyName);
			checkType(table.name + ".value", old.valueName, table.valueName);
		}
		// 同名定义也可能被手写表、暂时缺席的表或历史字段引用。
		for (var bean : current.beans.values()) {
			var old = previous.beans.get(bean.name);
			if (old != null)
				checkBean(old, bean);
		}
		return List.copyOf(backups);
	}

	private static IllegalStateException incompatible(String path, String reason) {
		return new IllegalStateException("Found Incompatible " + path + ": " + reason);
	}

	private static Set<String> usedKeys(Schemas schemas, @Nullable Schemas history) {
		var pending = new ArrayDeque<String>();
		for (var table : schemas.tables.values())
			pending.add(table.keyName);
		for (var bean : schemas.beans.values())
			enqueueContainerKeys(pending, bean);
		// mergeHistory 会保留缺席表。只追踪这些表仍依赖的旧定义，同名定义以本次装配为准。
		if (history != null) {
			var retained = new ArrayDeque<String>();
			for (var table : history.tables.values()) {
				if (!schemas.tables.containsKey(table.name)) {
					pending.add(table.keyName);
					retained.add(table.keyName);
					retained.add(table.valueName);
				}
			}
			var seen = new HashSet<String>();
			while (!retained.isEmpty()) {
				var name = retained.remove();
				var bean = history.beans.get(name);
				if (bean != null && !schemas.beans.containsKey(name) && seen.add(name)) {
					enqueueContainerKeys(pending, bean);
					enqueueReferences(retained, bean);
				}
			}
		}
		var keys = new HashSet<String>();
		while (!pending.isEmpty()) {
			var name = pending.remove();
			var bean = schemas.beans.get(name);
			if (bean == null && history != null)
				bean = history.beans.get(name);
			if (bean != null && bean.isBeanKey && keys.add(bean.name)) {
				for (var field : bean.getVariables().values())
					pending.add(field.typeName);
			}
		}
		return keys;
	}

	private static void enqueueContainerKeys(ArrayDeque<String> pending, Bean bean) {
		for (var field : bean.getVariables().values()) {
			if (!field.keyName.isEmpty())
				pending.addAll(List.of(field.keyName.split(",")));
			if (field.typeName.equals("set"))
				pending.add(field.valueName);
		}
	}

	private void checkType(String path, String old, String now) {
		var before = previous.beans.get(old);
		var after = current.beans.get(now);
		if (before != null && after != null)
			checkBean(before, after);
		else if (before != after || !isTypeNameCompatible(old, now))
			throw incompatible(path, old + " -> " + now);
	}

	private void checkBean(Bean old, Bean now) {
		if (!visited.add(new Pair(old, now)))
			return;
		boolean key = oldKeys.contains(old.name) && newKeys.contains(now.name);
		for (var field : old.getDeletedVars().values()) {
			var restored = now.getVariables().get(field.id);
			if (restored != null) {
				if (!allowReuse)
					throw incompatible(now.name, "reuse of deleted field " + field.id);
				checkField(now.name, field, restored);
			} else
				rememberRemoved(now, field);
		}
		for (var field : old.getVariables().values()) {
			var next = now.getVariables().get(field.id);
			if (next != null)
				checkField(now.name, field, next);
			else if (key)
				throw incompatible(now.name, "removed key field " + field.id);
			else
				rememberRemoved(now, field);
		}
	}

	// 多个旧 Bean 可能合并到同一新类型。备份前就要发现同一字段的历史冲突。
	private void rememberRemoved(Bean now, Variable field) {
		var existing = now.getDeletedVars().get(field.id);
		if (existing == null)
			existing = removed.computeIfAbsent(now.name, ignored -> new HashMap<>()).putIfAbsent(field.id, field);
		if (existing != null && !ByteBuffer.encode(existing).equals(ByteBuffer.encode(field)))
			throw incompatible(now.name, "conflicting history for field " + field.id);
	}

	private void checkField(String owner, Variable old, Variable now) {
		var path = owner + "." + now.name + "[" + now.id + "]";
		checkType(path, old.typeName, now.typeName);
		if (!old.keyName.isEmpty() || !now.keyName.isEmpty()) {
			var before = old.keyName.split(",", -1);
			var after = now.keyName.split(",", -1);
			if (before.length != after.length)
				throw incompatible(path, "key count changed");
			for (int i = 0; i < before.length; ++i)
				checkType(path + ".key" + i, before[i], after[i]);
		}
		checkType(path + ".value", old.valueName, now.valueName);
		for (var it = old.dynamicBeans.iterator(); it.moveToNext(); ) {
			var name = now.dynamicBeans.get(it.key());
			if (!it.value().equals(name))
				throw incompatible(path, "dynamic " + it.key() + " " + it.value() + " -> " + name);
			checkType(path + ".dynamic[" + it.key() + "]", it.value(), name);
		}
	}

	// V4 编解码仅复制持久化字段，不把临时类型引用或项目注册状态带入新快照。
	private Schemas mergeHistory() {
		var result = new Schemas();
		result.decode(ByteBuffer.encode(current));
		var pending = new ArrayDeque<String>();
		for (var table : previous.tables.values()) {
			if (!result.tables.containsKey(table.name)) {
				result.addTable(new Schemas.Table(table.name, table.keyName, table.valueName, table.version));
				pending.add(table.keyName);
				pending.add(table.valueName);
			}
		}
		removed.forEach((name, fields) -> {
			var deleted = result.beans.get(name).getDeletedVars();
			fields.forEach((id, field) -> deleted.put(id, field.copy()));
		});
		for (var bean : result.beans.values())
			enqueueReferences(pending, bean);
		while (!pending.isEmpty()) {
			var name = pending.remove();
			var old = previous.beans.get(name);
			if (old == null || result.beans.containsKey(name))
				continue;
			var copy = new Bean();
			copy.decode(ByteBuffer.encode(old));
			result.addBean(copy);
			enqueueReferences(pending, copy);
		}
		return result;
	}

	private static void enqueueReferences(ArrayDeque<String> pending, Bean bean) {
		for (var fields : List.of(bean.getVariables(), bean.getDeletedVars())) {
			for (var field : fields.values()) {
				pending.add(field.typeName);
				if (!field.keyName.isEmpty())
					pending.addAll(List.of(field.keyName.split(",")));
				pending.add(field.valueName);
				for (var it = field.dynamicBeans.iterator(); it.moveToNext(); )
					pending.add(it.value());
			}
		}
	}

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

	private static boolean isTypeNameCompatible(String typeName0, String typeName1) {
		if (typeName0.equals(typeName1))
			return true;
		var t0 = compatibleTable.get(typeName0);
		var t1 = compatibleTable.get(typeName1);
		return t0 != null && t0.equals(t1);
	}
}
