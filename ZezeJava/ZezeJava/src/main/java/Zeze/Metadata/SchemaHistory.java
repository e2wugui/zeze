package Zeze.Metadata;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import Zeze.Metadata.SchemaSnapshot.Bean;
import Zeze.Metadata.SchemaSnapshot.Field;
import org.jspecify.annotations.Nullable;

/** 一次比较的历史记录。预检保留缺席表及其依赖，发布时再补齐删除字段引用的类型。 */
final class SchemaHistory {
	private final SchemaSnapshot previous;
	private final SchemaSnapshot current;
	private final List<SchemaSnapshot.Table> absentTables = new ArrayList<>();
	private final Map<String, Bean> retainedBeans = new HashMap<>();
	private final Map<String, Map<Integer, Field>> deletedFields = new HashMap<>();

	// 预检只从缺席表出发，避免已移除的容器继续限制本次的 Key 变更。
	SchemaHistory(SchemaSnapshot previous, SchemaSnapshot current) {
		this.previous = previous;
		this.current = current;
		var pending = new ArrayDeque<String>();
		for (var table : previous.tables().values()) {
			if (!current.tables().containsKey(table.name())) {
				absentTables.add(table);
				pending.add(table.keyName());
				pending.add(table.valueName());
			}
		}
		collectDependencies(pending);
	}

	Iterable<SchemaSnapshot.Table> absentTables() {
		return absentTables;
	}

	Iterable<Bean> retainedBeans() {
		return retainedBeans.values();
	}

	@Nullable Bean previousBean(String name) {
		return previous.beans().get(name);
	}

	// 多个旧 Bean 可能合并到同一新类型。备份前就要发现同一字段的历史冲突。
	void rememberDeletedField(Bean now, Field field) {
		var existing = now.deletedFields().get(field.id());
		if (existing == null)
			existing = deletedFields.computeIfAbsent(now.name(), ignored -> new HashMap<>()).putIfAbsent(field.id(), field);
		if (existing != null && !existing.equals(field))
			throw new IllegalStateException("Found Incompatible " + now.name()
					+ ": conflicting history for field " + field.id());
	}

	SchemaSnapshot merge() {
		if (deletedFields.isEmpty() && absentTables.isEmpty()
				&& current.beans().keySet().containsAll(previous.beans().keySet()))
			return current;
		var result = current.toBuilder();
		absentTables.forEach(result::addTable);
		applyDeletedFields(result);
		// 发布时再补齐当前定义和删除字段引用的旧 Bean，已遍历的缺席表依赖可直接复用。
		var pending = new ArrayDeque<String>();
		for (var bean : result.beans.values())
			enqueueReferences(pending, bean);
		collectDependencies(pending);
		retainedBeans.values().forEach(result::addBean);
		return result.build();
	}

	private void applyDeletedFields(SchemaSnapshot.Builder result) {
		deletedFields.forEach((name, fields) -> {
			var bean = result.beans.get(name);
			var deleted = new ArrayList<>(bean.deletedFields().values());
			deleted.addAll(fields.values());
			result.beans.put(name, new Bean(name, bean.isBeanKey(), bean.fields().values(), deleted));
		});
	}

	private void collectDependencies(ArrayDeque<String> pending) {
		while (!pending.isEmpty()) {
			var name = pending.remove();
			var old = previous.beans().get(name);
			if (old != null && !current.beans().containsKey(name) && retainedBeans.putIfAbsent(name, old) == null)
				enqueueReferences(pending, old);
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
}
