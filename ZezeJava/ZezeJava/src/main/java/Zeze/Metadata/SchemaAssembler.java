package Zeze.Metadata;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import Zeze.Metadata.DynamicRegistry.Binding;
import Zeze.Metadata.Schema.BeanDef;
import Zeze.Metadata.Schema.CollectionRef;
import Zeze.Metadata.Schema.Definition;
import Zeze.Metadata.Schema.DynamicDef;
import Zeze.Metadata.Schema.Extension;
import Zeze.Metadata.Schema.GridRef;
import Zeze.Metadata.Schema.MapRef;
import Zeze.Metadata.Schema.Ref;
import Zeze.Metadata.Schema.Scalar;
import Zeze.Metadata.Schema.TableDef;
import Zeze.Metadata.Schema.TypeRef;
import Zeze.Util.Action1;
import org.jspecify.annotations.Nullable;

/** 项目声明与装配入口。每次装配独立遍历，不从上一次的结果推断手写定义。 */
public class SchemaAssembler {
	private final @Nullable SchemaSnapshot manual;
	private final IdentityHashMap<DynamicDef, LinkedHashSet<BeanDef>> extensions = new IdentityHashMap<>();
	private final HashMap<String, Definition> definitionsByName = new HashMap<>();

	public SchemaAssembler() {
		manual = null;
	}

	/** 手写定义作为每次装配的输入，装配期间不得修改。 */
	public SchemaAssembler(SchemaSnapshot manual) {
		this.manual = manual;
	}

	protected SchemaAssembler(List<Extension> definitions) {
		this();
		registerExtensions(definitions);
	}

	/** 持久化只采用显式声明，不能受同一进程内其他应用的注册顺序影响。 */
	public final synchronized void registerExtensions(List<Extension> registrations) {
		var definitions = new ArrayList<Binding>(registrations.size());
		var names = new HashMap<>(definitionsByName);
		for (var registration : registrations) {
			var extension = new Binding(
					Schema.requireStatic(registration.target(), "REGISTRY", DynamicRegistry.class),
					Schema.requireStatic(registration.candidate(), "SCHEMA", BeanDef.class));
			definitions.add(extension);
			for (Definition def : List.of(extension.target().schema, extension.candidate())) {
				if (names.computeIfAbsent(def.name(), ignored -> def) != def)
					throw new IllegalStateException("Conflicting schema definition " + def.name());
			}
		}
		DynamicRegistry.registerExtensions(definitions);
		definitionsByName.putAll(names);
		for (var extension : definitions)
			extensions.computeIfAbsent(extension.target().schema, ignored -> new LinkedHashSet<>())
					.add(extension.candidate());
	}

	public final synchronized SchemaSnapshot assemble(Iterable<? extends Zeze.Transaction.Table> registered) {
		var graph = new Graph();
		for (var table : registered) {
			if (!table.isMemory()) {
				var def = Schema.tableDefOf(table);
				if (def != null)
					graph.add(table.getName(), def);
			}
		}
		if (manual != null)
			manual.copyTo(graph.schemas);
		graph.schemas.definitions = graph.definitions;
		return graph.schemas;
	}

	/** Application 持开表锁串行调用。同一快照内按完整装配规则检查定义，发布成功后才合入。 */
	public final void openTable(SchemaSnapshot current, String name, TableDef definition, Action1<SchemaSnapshot> openAndPublish)
			throws Exception {
		var graph = new Graph();
		synchronized (this) {
			graph.add(name, definition);
		}
		graph.checkAgainst(current, name);
		var pending = graph.schemas;
		openAndPublish.run(pending);
		var installed = current.definitions;
		if (installed == null)
			current.definitions = graph.definitions;
		else {
			installed.byName.putAll(graph.definitions.byName);
			installed.beansByTypeId.putAll(graph.definitions.beansByTypeId);
		}
		pending.beans.forEach(current.beans::putIfAbsent);
		current.tables.putAll(pending.tables);
	}

	/** Mark each definition before following recursive edges. */
	private final class Graph {
		private final SchemaSnapshot schemas = new SchemaSnapshot();
		private final SchemaSnapshot.Definitions definitions = new SchemaSnapshot.Definitions();

		void checkAgainst(SchemaSnapshot current, String name) {
			var table = current.tables.get(name);
			if (table != null) {
				// 已关闭的表可以按原定义重新打开，不能借此替换同名表。
				var next = schemas.tables.get(name);
				if (table.version != next.version || !table.keyName.equals(next.keyName)
						|| !table.valueName.equals(next.valueName))
					throw new IllegalStateException("Conflicting schema table " + name);
			}
			var installed = current.definitions;
			for (var def : definitions.byName.values()) {
				var old = installed != null ? installed.byName.get(def.name()) : null;
				if (old == def)
					continue;
				// 手写 Bean 没有静态定义，和完整装配一样拒绝同名覆盖。
				if (old != null || def instanceof BeanDef && current.beans.containsKey(def.name()))
					throw new IllegalStateException("Conflicting schema definition " + def.name());
				if (installed != null && def instanceof BeanDef b && !(b.factories instanceof Schema.Key)) {
					var other = installed.beansByTypeId.get(b.typeId);
					if (other != null)
						throw new IllegalStateException("Conflicting typeId " + b.typeId
								+ " for " + b.name + " and " + other.name);
				}
			}
		}

		void add(String name, TableDef table) {
			var key = visit(table.key(), null);
			var value = Schema.requireStatic(table.value(), "SCHEMA", BeanDef.class);
			visitBean(value);
			schemas.addTable(new SchemaSnapshot.Table(name, key, value.name, table.version()));
		}

		private String visit(TypeRef type, SchemaSnapshot.@Nullable Variable field) {
			return switch (type) {
				case Scalar(var name) -> name;
				case Ref(var target) -> switch (Schema.requireStatic(target, "SCHEMA", Definition.class)) {
					case BeanDef b -> {
						visitBean(b);
						yield b.name;
					}
					case DynamicDef d -> {
						if (field == null)
							throw new IllegalStateException("Invalid dynamic field " + d.name());
						visitDynamic(d, field);
						yield "dynamic";
					}
				};
				case CollectionRef(var name, var value) -> {
					if (field != null)
						field.valueName = visit(value, field);
					yield name;
				}
				case MapRef(var name, var key, var value) -> {
					if (field != null) {
						field.keyName = visit(key, null);
						field.valueName = visit(value, field);
					}
					yield name;
				}
				case GridRef(var rowKey, var colKey, var value) -> {
					if (field != null) {
						field.keyName = visit(rowKey, null) + "," + visit(colKey, null);
						field.valueName = visit(value, field);
					}
					yield "gtable";
				}
			};
		}

		private void visitDynamic(DynamicDef d, SchemaSnapshot.Variable field) {
			boolean first = mark(d);
			d.staticIndex().forEach((wireId, bean) -> {
				field.dynamicBeans.put(wireId, bean.name);
				if (first)
					visitBean(bean);
			});
			var candidates = extensions.get(d);
			if (candidates != null) {
				for (var bean : candidates) {
					var existing = field.dynamicBeans.putIfAbsent(bean.typeId, bean.name);
					if (existing != null && !existing.equals(bean.name))
						throw new IllegalStateException("Conflicting candidate " + bean.name + " in " + d.name());
					if (first)
						visitBean(bean);
				}
			}
		}

		private boolean mark(Definition d) {
			var old = definitions.byName.putIfAbsent(d.name(), d);
			if (old != null && old != d || definitionsByName.getOrDefault(d.name(), d) != d)
				throw new IllegalStateException("Conflicting schema definition " + d.name());
			return old == null;
		}

		private void visitBean(BeanDef b) {
			if (!mark(b))
				return;
			boolean key = b.factories instanceof Schema.Key;
			if (!key && definitions.beansByTypeId.putIfAbsent(b.typeId, b) != null)
				throw new IllegalStateException("Conflicting typeId " + b.typeId + " for " + b.name);
			var bean = new SchemaSnapshot.Bean(b.name, key);
			schemas.addBean(bean);
			for (var f : b.fields) {
				var v = new SchemaSnapshot.Variable();
				v.id = f.id();
				v.name = f.name();
				v.typeName = visit(f.type(), v);
				bean.addVariable(v);
			}
		}
	}
}
