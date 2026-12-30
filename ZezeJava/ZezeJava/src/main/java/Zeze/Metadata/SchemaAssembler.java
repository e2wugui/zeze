package Zeze.Metadata;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/** 项目声明与装配入口。每次装配独立遍历，不从上一次的结果推断手写定义。 */
public final class SchemaAssembler {
	private static final class Definitions {
		final HashMap<String, Definition> byName = new HashMap<>();
		final LongHashMap<BeanDef> beansByTypeId = new LongHashMap<>();
	}

	// 配置按注册批次替换，已经装配的表和后续增量始终使用同一份扩展定义。
	private record Bindings(Map<DynamicDef, LinkedHashSet<BeanDef>> extensions, Map<String, Definition> names) {
	}

	private final @Nullable SchemaSnapshot manual;
	private Bindings bindings = new Bindings(Map.of(), Map.of());

	public SchemaAssembler() {
		this(null);
	}

	public SchemaAssembler(@Nullable SchemaSnapshot manual) {
		this.manual = manual;
	}

	public @Nullable SchemaSnapshot manual() {
		return manual;
	}

	public synchronized SchemaAssembler withManual(SchemaSnapshot snapshot) {
		var result = new SchemaAssembler(snapshot);
		result.bindings = bindings;
		return result;
	}

	/** 持久化只采用显式声明，不能受同一进程内其他应用的注册顺序影响。 */
	public synchronized void registerExtensions(List<Extension> registrations) {
		var names = new HashMap<>(bindings.names());
		var extensions = new IdentityHashMap<DynamicDef, LinkedHashSet<BeanDef>>();
		bindings.extensions().forEach((type, beans) -> extensions.put(type, new LinkedHashSet<>(beans)));
		for (var extension : registrations) {
			for (Definition def : List.of(extension.target().schema, extension.candidate())) {
				if (names.computeIfAbsent(def.name(), ignored -> def) != def)
					throw new IllegalStateException("Conflicting schema definition " + def.name());
			}
			extensions.computeIfAbsent(extension.target().schema, ignored -> new LinkedHashSet<>())
					.add(extension.candidate());
		}
		DynamicRegistry.registerExtensions(registrations);
		bindings = new Bindings(extensions, names);
	}

	public SchemaSnapshot assemble(Iterable<? extends Zeze.Transaction.Table> registered) {
		return assembleRuntime(registered, manual != null ? manual.appVersion() : 0).snapshot();
	}

	public synchronized Assembly assembleRuntime(Iterable<? extends Zeze.Transaction.Table> registered, long appVersion) {
		var graph = new Graph(bindings);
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
		return new Assembly(graph);
	}

	/** 每次装配独占运行态索引。读者在开表期间仍可取得上一次成功安装的快照。 */
	public static final class Assembly {
		private final Bindings bindings;
		private boolean opening;
		private final SchemaSnapshot.Builder current;
		private final Definitions installed;
		private @Nullable SchemaSnapshot cached;

		private Assembly(Graph graph) {
			bindings = graph.bindings;
			current = graph.schemas;
			installed = graph.definitions;
		}

		public synchronized SchemaSnapshot snapshot() {
			if (cached == null)
				cached = current.build();
			return cached;
		}

		/** Application 持开表锁串行调用。发布成功后才安装增量并使缓存失效。 */
		public void openTable(String name, TableDef definition, Action1<SchemaSnapshot> openAndPublish)
				throws Exception {
			synchronized (this) {
				if (opening)
					throw new IllegalStateException("Schema installation already in progress: " + name);
				opening = true;
			}
			try {
				var graph = new Graph(bindings);
				graph.add(name, definition);
				graph.checkAgainst(current, installed, name);
				var pending = graph.schemas.appVersion(current.appVersion).build();
				openAndPublish.run(pending);
				synchronized (this) {
					installed.byName.putAll(graph.definitions.byName);
					installed.beansByTypeId.putAll(graph.definitions.beansByTypeId);
					pending.beans().forEach(current.beans::putIfAbsent);
					current.tables.putAll(pending.tables());
					cached = null;
				}
			} finally {
				synchronized (this) {
					opening = false;
				}
			}
		}
	}

	private static final class FieldBuilder {
		String keyName = "";
		String valueName = "";
		Map<Long, String> dynamicBeans = Map.of();
	}

	/** Mark each definition before following recursive edges. */
	private static final class Graph {
		private final Bindings bindings;
		private final SchemaSnapshot.Builder schemas = new SchemaSnapshot.Builder();
		private final Definitions definitions = new Definitions();

		Graph(Bindings bindings) {
			this.bindings = bindings;
		}

		void checkAgainst(SchemaSnapshot.Builder current, Definitions installed, String name) {
			var table = current.tables.get(name);
			if (table != null) {
				// 已关闭的表可以按原定义重新打开，不能借此替换同名表。
				var next = schemas.tables.get(name);
				if (!table.equals(next))
					throw new IllegalStateException("Conflicting schema table " + name);
			}
			for (var def : definitions.byName.values()) {
				var old = installed.byName.get(def.name());
				if (old == def)
					continue;
				// 手写 Bean 没有静态定义，和完整装配一样拒绝同名覆盖。
				if (old != null || def instanceof BeanDef && current.beans.containsKey(def.name()))
					throw new IllegalStateException("Conflicting schema definition " + def.name());
				if (def instanceof BeanDef b && !(b.factories instanceof Schema.Key)) {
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

		private String visit(TypeRef type, @Nullable FieldBuilder field) {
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
						yield BuiltinType.DYNAMIC.wireName;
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
					yield BuiltinType.GTABLE.wireName;
				}
			};
		}

		private void visitDynamic(DynamicDef d, FieldBuilder field) {
			boolean first = mark(d);
			field.dynamicBeans = new HashMap<>();
			d.staticIndex().forEach((wireId, bean) -> {
				field.dynamicBeans.put(wireId, bean.name);
				if (first)
					visitBean(bean);
			});
			var candidates = bindings.extensions().get(d);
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
			if (old != null && old != d || bindings.names().getOrDefault(d.name(), d) != d)
				throw new IllegalStateException("Conflicting schema definition " + d.name());
			return old == null;
		}

		private void visitBean(BeanDef b) {
			if (!mark(b))
				return;
			boolean key = b.factories instanceof Schema.Key;
			if (!key && definitions.beansByTypeId.putIfAbsent(b.typeId, b) != null)
				throw new IllegalStateException("Conflicting typeId " + b.typeId + " for " + b.name);
			var fields = new java.util.ArrayList<SchemaSnapshot.Field>();
			for (var f : b.fields) {
				var v = new FieldBuilder();
				var typeName = visit(f.type(), v);
				fields.add(new SchemaSnapshot.Field(f.id(), f.name(), typeName, v.keyName, v.valueName, v.dynamicBeans));
			}
			schemas.addBean(new SchemaSnapshot.Bean(b.name, key, fields, List.of()));
		}
	}
}
