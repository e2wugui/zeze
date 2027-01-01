package Zeze.Metadata;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import Zeze.Metadata.Schema.BeanDef;
import Zeze.Metadata.Schema.CollectionRef;
import Zeze.Metadata.Schema.Definition;
import Zeze.Metadata.Schema.DynamicDef;
import Zeze.Metadata.Schema.FieldDef;
import Zeze.Metadata.Schema.GridRef;
import Zeze.Metadata.Schema.MapRef;
import Zeze.Metadata.Schema.Ref;
import Zeze.Metadata.Schema.Scalar;
import Zeze.Metadata.Schema.TableDef;
import Zeze.Metadata.Schema.TypeRef;
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/** 项目声明与装配入口。每次装配独立遍历，不从上一次的结果推断手写定义。 */
public final class SchemaAssembler {
	private static final class Definitions {
		private final HashMap<String, Definition> byName = new HashMap<>();
		private final LongHashMap<BeanDef> beansByTypeId = new LongHashMap<>();

		boolean register(Definition def) {
			Schema.checkLinkedDefinition(def);
			if (!Schema.registerName(byName, def))
				return false;
			if (def instanceof BeanDef bean && hasTypeId(bean))
				Schema.checkTypeId(bean, beansByTypeId.putIfAbsent(bean.typeId, bean));
			return true;
		}

		private static boolean hasTypeId(BeanDef bean) {
			return !(bean.factories instanceof Schema.Key);
		}

		void checkAgainst(Definitions installed, SchemaSnapshot.Builder current) {
			for (var def : byName.values()) {
				var old = installed.byName.get(def.name());
				if (old == def)
					continue;
				// 手写 Bean 没有静态定义，和完整装配一样拒绝同名覆盖。
				if (old != null || def instanceof BeanDef && current.beans.containsKey(def.name()))
					throw new IllegalStateException("Conflicting schema definition " + def.name());
				if (def instanceof BeanDef bean && hasTypeId(bean))
					Schema.checkTypeId(bean, installed.beansByTypeId.get(bean.typeId));
			}
		}

		void install(Definitions additions) {
			byName.putAll(additions.byName);
			beansByTypeId.putAll(additions.beansByTypeId);
		}
	}

	private final @Nullable SchemaSnapshot manual;

	public SchemaAssembler() {
		this(null);
	}

	public SchemaAssembler(@Nullable SchemaSnapshot manual) {
		this.manual = manual;
	}

	public @Nullable SchemaSnapshot manual() {
		return manual;
	}

	public SchemaSnapshot assemble(Iterable<? extends Zeze.Transaction.Table> registered) {
		return assembleRuntime(registered, manual != null ? manual.appVersion() : 0).snapshot();
	}

	public SchemaRuntime assembleRuntime(
			Iterable<? extends Zeze.Transaction.Table> registered, long appVersion) {
		var graph = new Graph();
		for (var table : registered) {
			if (!table.isMemory()) {
				var def = Schema.tableDefOf(table);
				if (def != null)
					graph.add(table.getName(), def);
			}
		}
		if (manual != null) {
			manual.tables().values().forEach(graph.schemas::addTable);
			manual.beans().values().forEach(graph.schemas::addBean);
		}
		graph.schemas.appVersion(appVersion);
		return new SchemaRuntime(graph);
	}

	private static final class FieldBuilder {
		String keyName = "";
		String valueName = "";
		Map<Long, String> dynamicBeans = Map.of();
	}

	/** Mark each definition before following recursive edges. */
	static final class Graph {
		private final SchemaSnapshot.Builder schemas = new SchemaSnapshot.Builder();
		private final Definitions definitions = new Definitions();
		private final IdentityHashMap<DynamicDef, Map<Long, String>> dynamicBeans = new IdentityHashMap<>();

		SchemaSnapshot snapshot() {
			return schemas.build();
		}

		Graph prepare(String name, TableDef table) {
			var delta = new Graph();
			delta.add(name, table);
			delta.checkAgainst(schemas, definitions, name);
			delta.schemas.appVersion(schemas.appVersion);
			return delta;
		}

		void install(Graph delta) {
			definitions.install(delta.definitions);
			delta.schemas.beans.forEach(schemas.beans::putIfAbsent);
			schemas.tables.putAll(delta.schemas.tables);
		}

		private void checkAgainst(SchemaSnapshot.Builder current, Definitions installed, String name) {
			var table = current.tables.get(name);
			if (table != null) {
				// 已关闭的表可以按原定义重新打开，不能借此替换同名表。
				var next = schemas.tables.get(name);
				if (!table.equals(next))
					throw new IllegalStateException("Conflicting schema table " + name);
			}
			definitions.checkAgainst(installed, current);
		}

		private void add(String name, TableDef table) {
			var key = resolveKey(table.key);
			var value = Schema.requireStatic(table.value, "SCHEMA", BeanDef.class);
			visitBean(value);
			schemas.addTable(new SchemaSnapshot.Table(name, key, value.name, table.version));
		}

		private String resolveKey(TypeRef type) {
			if (type instanceof Scalar scalar)
				return scalar.name();
			if (type instanceof Ref ref) {
				var bean = Schema.requireStatic(ref.target(), "SCHEMA", BeanDef.class);
				visitBean(bean);
				return bean.name;
			}
			throw new IllegalStateException("Invalid schema key " + type);
		}

		private String resolveValue(TypeRef type, FieldBuilder field) {
			if (type instanceof Scalar scalar)
				return scalar.name();
			if (!(type instanceof Ref ref))
				throw new IllegalStateException("Invalid schema value " + type);
			return switch (Schema.requireStatic(ref.target(), "SCHEMA", Definition.class)) {
			case BeanDef bean -> {
				visitBean(bean);
				yield bean.name;
			}
			case DynamicDef dynamic -> {
				visitDynamic(dynamic, field);
				yield BuiltinType.DYNAMIC.wireName;
			}
			};
		}

		private SchemaSnapshot.Field buildField(FieldDef def) {
			var field = new FieldBuilder();
			var typeName = switch (def.type()) {
			case Scalar scalar -> scalar.name();
			case Ref ref -> resolveValue(ref, field);
			case CollectionRef(var name, var value) -> {
				field.valueName = resolveValue(value, field);
				yield name;
			}
			case MapRef(var name, var key, var value) -> {
				field.keyName = resolveKey(key);
				field.valueName = resolveValue(value, field);
				yield name;
			}
			case GridRef(var rowKey, var colKey, var value) -> {
				field.keyName = resolveKey(rowKey) + "," + resolveKey(colKey);
				field.valueName = resolveValue(value, field);
				yield BuiltinType.GTABLE.wireName;
			}
			};
			return new SchemaSnapshot.Field(def.id(), def.name(), typeName, field.keyName, field.valueName,
					field.dynamicBeans);
		}

		private void visitDynamic(DynamicDef d, FieldBuilder field) {
			var cached = dynamicBeans.get(d);
			if (cached != null) {
				field.dynamicBeans = cached;
				return;
			}
			definitions.register(d);
			var map = new HashMap<Long, String>();
			var targets = new ArrayList<BeanDef>();
			d.persistentIndex().forEach((wireId, bean) -> {
				map.put(wireId, bean.name);
				targets.add(bean);
			});
			var frozen = Map.copyOf(map);
			dynamicBeans.put(d, frozen);
			field.dynamicBeans = frozen;
			for (var bean : targets)
				visitBean(bean);
		}

		private void visitBean(BeanDef b) {
			if (!definitions.register(b))
				return;
			boolean key = b.factories instanceof Schema.Key;
			var fields = new ArrayList<SchemaSnapshot.Field>();
			for (var f : b.fields)
				fields.add(buildField(f));
			schemas.addBean(new SchemaSnapshot.Bean(b.name, key, fields, List.of()));
		}
	}
}
