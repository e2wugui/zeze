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
import Zeze.Metadata.Schema.FieldDef;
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
		private final HashMap<String, Definition> byName = new HashMap<>();
		private final LongHashMap<BeanDef> beansByTypeId = new LongHashMap<>();

		static boolean registerName(Map<String, Definition> names, Definition def) {
			var old = names.putIfAbsent(def.name(), def);
			if (old != null && old != def)
				throw new IllegalStateException("Conflicting schema definition " + def.name());
			return old == null;
		}

		boolean register(Definition def, Bindings bindings) {
			if (bindings.names().getOrDefault(def.name(), def) != def)
				throw new IllegalStateException("Conflicting schema definition " + def.name());
			if (!registerName(byName, def))
				return false;
			if (def instanceof BeanDef bean && hasTypeId(bean))
				checkTypeId(bean, beansByTypeId.putIfAbsent(bean.typeId, bean));
			return true;
		}

		private static boolean hasTypeId(BeanDef bean) {
			return !(bean.factories instanceof Schema.Key);
		}

		private static void checkTypeId(BeanDef bean, @Nullable BeanDef other) {
			if (other != null)
				throw new IllegalStateException("Conflicting typeId " + bean.typeId
						+ " for " + bean.name + " and " + other.name);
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
					checkTypeId(bean, installed.beansByTypeId.get(bean.typeId));
			}
		}

		void install(Definitions additions) {
			byName.putAll(additions.byName);
			beansByTypeId.putAll(additions.beansByTypeId);
		}
	}

	// 配置按注册批次替换，已经装配的表和后续增量始终使用同一份扩展定义。
	private record Bindings(Map<DynamicDef, LinkedHashSet<BeanDef>> extensions,
							Map<String, Definition> names) {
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
			Definitions.registerName(names, extension.target().schema);
			Definitions.registerName(names, extension.candidate());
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
			beginOpening(name);
			try {
				var delta = prepare(name, definition);
				openAndPublish.run(delta.snapshot());
				install(delta);
			} finally {
				endOpening();
			}
		}

		private synchronized void beginOpening(String name) {
			if (opening)
				throw new IllegalStateException("Schema installation already in progress: " + name);
			opening = true;
		}

		private synchronized void endOpening() {
			opening = false;
		}

		private record Delta(SchemaSnapshot snapshot, Definitions definitions) {
		}

		private Delta prepare(String name, TableDef definition) {
			var graph = new Graph(bindings);
			graph.add(name, definition);
			graph.checkAgainst(current, installed, name);
			return new Delta(graph.schemas.appVersion(current.appVersion).build(), graph.definitions);
		}

		private synchronized void install(Delta delta) {
			installed.install(delta.definitions());
			delta.snapshot().beans().forEach(current.beans::putIfAbsent);
			current.tables.putAll(delta.snapshot().tables());
			cached = null;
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
			definitions.checkAgainst(installed, current);
		}

		void add(String name, TableDef table) {
			var key = resolveKey(table.key());
			var value = Schema.requireStatic(table.value(), "SCHEMA", BeanDef.class);
			visitBean(value);
			schemas.addTable(new SchemaSnapshot.Table(name, key, value.name, table.version()));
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
			boolean first = definitions.register(d, bindings);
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

		private void visitBean(BeanDef b) {
			if (!definitions.register(b, bindings))
				return;
			boolean key = b.factories instanceof Schema.Key;
			var fields = new java.util.ArrayList<SchemaSnapshot.Field>();
			for (var f : b.fields)
				fields.add(buildField(f));
			schemas.addBean(new SchemaSnapshot.Bean(b.name, key, fields, List.of()));
		}
	}
}
