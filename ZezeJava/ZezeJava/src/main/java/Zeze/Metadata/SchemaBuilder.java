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
import Zeze.Metadata.Schema.HasBean;
import Zeze.Metadata.Schema.HasData;
import Zeze.Metadata.Schema.MapRef;
import Zeze.Metadata.Schema.Ref;
import Zeze.Metadata.Schema.Scalar;
import Zeze.Metadata.Schema.TableDef;
import Zeze.Metadata.Schema.TypeRef;
import Zeze.Util.Action1;
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/** 项目声明与装配入口。每次装配独立遍历，不从上一次的结果推断手写定义。 */
public class SchemaBuilder {
	private final @Nullable Schemas manual;
	private final IdentityHashMap<DynamicDef, LinkedHashSet<BeanDef>> extensions = new IdentityHashMap<>();
	private final HashMap<String, Definition> namesByType = new HashMap<>();

	public SchemaBuilder() {
		manual = null;
	}

	/** 手写定义作为每次装配的输入，装配期间不得修改。 */
	public SchemaBuilder(Schemas manual) {
		this.manual = manual;
	}

	protected SchemaBuilder(List<Extension> definitions) {
		this();
		registerExtensions(definitions);
	}

	/** 持久化只采用显式声明，不能受同一进程内其他应用的注册顺序影响。 */
	public final synchronized void registerExtensions(List<Extension> registrations) {
		var definitions = new ArrayList<Binding>(registrations.size());
		var names = new HashMap<>(namesByType);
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
		namesByType.putAll(names);
		for (var extension : definitions)
			extensions.computeIfAbsent(extension.target().schema, ignored -> new LinkedHashSet<>())
					.add(extension.candidate());
	}

	public final synchronized Schemas assemble(Iterable<? extends Zeze.Transaction.Table> registered) {
		var graph = new Graph();
		for (var table : registered) {
			if (!table.isMemory()) {
				var def = Schema.tableDefOf(table);
				if (def != null)
					graph.add(table.getName(), def);
			}
		}
		var result = graph.schemas;
		if (manual != null) {
			result.setAppVersion(manual.getAppVersion());
			for (var table : manual.tables.values())
				result.addTable(new Schemas.Table(table.name, table.keyName, table.valueName, table.version));
			for (var bean : manual.beans.values())
				result.addBean(bean.copy());
		}
		return result;
	}

	/** Application 在开表锁内调用。检查、开表及发布全部成功后才合入当前快照。 */
	public final void openTable(Schemas current, String name, TableDef definition, Action1<Schemas> openAndPublish)
			throws Exception {
		var graph = new Graph();
		synchronized (this) {
			graph.add(name, definition);
		}
		var pending = graph.schemas;
		openAndPublish.run(pending);
		pending.beans.forEach(current.beans::putIfAbsent);
		current.tables.putAll(pending.tables);
	}

	/** Mark each definition before following recursive edges. */
	private final class Graph {
		private final Schemas schemas = new Schemas();
		private final HashMap<String, Definition> visited = new HashMap<>();
		private final LongHashMap<BeanDef> ids = new LongHashMap<>();

		void add(String name, TableDef table) {
			var key = visit(table.key(), null);
			var value = Schema.requireStatic(table.value(), "SCHEMA", BeanDef.class);
			visitBean(value);
			schemas.addTable(new Schemas.Table(name, key, value.name, table.version()));
		}

		private String visit(TypeRef type, Schemas.@Nullable Variable field) {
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

		private void visitDynamic(DynamicDef d, Schemas.Variable field) {
			boolean first = mark(d);
			var classes = first ? new IdentityHashMap<Class<?>, BeanDef>() : null;
			for (var c : d.candidates()) {
				var bean = Schema.requireStatic(c.target(), "SCHEMA", BeanDef.class);
				if (field.dynamicBeans.putIfAbsent(c.wireId(), bean.name) != null)
					throw new IllegalStateException("Duplicate candidate " + d.name());
				if (classes != null) {
					DynamicRegistry.validate(d, c.wireId(), bean);
					if (bean.factories instanceof HasBean bf && classes.put(bf.bean().type(), bean) != null
							|| bean.factories instanceof HasData df && classes.put(df.data().type(), bean) != null)
						throw new IllegalStateException("Duplicate candidate " + bean.name + " in " + d.name());
					visitBean(bean);
				}
			}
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
			var old = visited.putIfAbsent(d.name(), d);
			if (old != null && old != d || namesByType.getOrDefault(d.name(), d) != d)
				throw new IllegalStateException("Conflicting schema definition " + d.name());
			return old == null;
		}

		private void visitBean(BeanDef b) {
			if (!mark(b))
				return;
			boolean key = b.factories instanceof Schema.Key;
			if (!key && ids.putIfAbsent(b.typeId, b) != null)
				throw new IllegalStateException("Conflicting typeId " + b.typeId + " for " + b.name);
			var bean = new Schemas.Bean(b.name, key);
			schemas.addBean(bean);
			for (var f : b.fields) {
				var v = new Schemas.Variable();
				v.id = f.id();
				v.name = f.name();
				v.typeName = visit(f.type(), v);
				bean.addVariable(v);
			}
		}
	}
}
