package Zeze.Metadata;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import Zeze.Metadata.Schema.BeanDef;
import Zeze.Metadata.Schema.CollectionRef;
import Zeze.Metadata.Schema.Definition;
import Zeze.Metadata.Schema.DefinitionIndex;
import Zeze.Metadata.Schema.DynamicDef;
import Zeze.Metadata.Schema.FieldDef;
import Zeze.Metadata.Schema.GridRef;
import Zeze.Metadata.Schema.MapRef;
import Zeze.Metadata.Schema.Ref;
import Zeze.Metadata.Schema.Scalar;
import Zeze.Metadata.Schema.SimpleRef;
import Zeze.Metadata.Schema.TableDef;
import Zeze.Util.Action1;
import org.jspecify.annotations.Nullable;

/** 项目声明与装配入口。每次装配独立遍历，不从上一次的结果推断手写定义。 */
public final class SchemaAssembler {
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

	public Assembly assembleRuntime(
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
		return new Assembly(graph);
	}

	/** 每次装配独占一份运行态。开表期间读者仍可无锁取得上一次成功安装的快照。 */
	public static final class Assembly {
		private final Graph installed;
		private volatile SchemaSnapshot snapshot;
		private final AtomicBoolean opening = new AtomicBoolean();

		private Assembly(Graph installed) {
			this.installed = installed;
			snapshot = installed.snapshot();
		}

		public SchemaSnapshot snapshot() {
			return snapshot;
		}

		/** 回调只接收本次增量。开表和发布都成功后才安装，失败时允许重试。 */
		public void openTable(String name, TableDef definition, Action1<SchemaSnapshot> openAndPublish)
				throws Exception {
			if (!opening.compareAndSet(false, true))
				throw new IllegalStateException("Schema installation already in progress: " + name);
			try {
				var delta = installed.prepare(name, definition);
				openAndPublish.run(delta.snapshot());
				installed.install(delta);
				snapshot = installed.snapshot();
			} finally {
				opening.set(false);
			}
		}
	}

	private record ResolvedValue(String name, Map<Long, String> dynamicBeans) {
		ResolvedValue(String name) {
			this(name, Map.of());
		}
	}

	/** Mark each definition before following recursive edges. */
	private static final class Graph {
		private final SchemaSnapshot.Builder schemas = new SchemaSnapshot.Builder();
		private final DefinitionIndex definitions = new DefinitionIndex();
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

		private void checkAgainst(SchemaSnapshot.Builder current, DefinitionIndex installed, String name) {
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

		private String resolveKey(SimpleRef type) {
			return switch (type) {
			case Scalar scalar -> scalar.name();
			case Ref ref -> {
				var bean = Schema.requireStatic(ref.target(), "SCHEMA", BeanDef.class);
				visitBean(bean);
				yield bean.name;
			}
			};
		}

		private ResolvedValue resolveValue(SimpleRef type) {
			return switch (type) {
			case Scalar scalar -> new ResolvedValue(scalar.name());
			case Ref ref -> switch (Schema.requireStatic(ref.target(), "SCHEMA", Definition.class)) {
				case BeanDef bean -> {
					visitBean(bean);
					yield new ResolvedValue(bean.name);
				}
				case DynamicDef dynamic -> new ResolvedValue(BuiltinType.DYNAMIC.wireName, visitDynamic(dynamic));
			};
			};
		}

		private SchemaSnapshot.Field buildField(FieldDef def) {
			return switch (def.type()) {
			case SimpleRef ref -> {
				var value = resolveValue(ref);
				yield new SchemaSnapshot.Field(def.id(), def.name(), value.name(), "", "", value.dynamicBeans());
			}
			case CollectionRef(var name, var value) -> container(def, name, "", resolveValue(value));
			case MapRef(var name, var key, var value) -> container(def, name, resolveKey(key), resolveValue(value));
			case GridRef(var row, var col, var value) -> container(def, BuiltinType.GTABLE.wireName,
					resolveKey(row) + "," + resolveKey(col), resolveValue(value));
			};
		}

		private static SchemaSnapshot.Field container(FieldDef def, String type, String key, ResolvedValue value) {
			return new SchemaSnapshot.Field(def.id(), def.name(), type, key, value.name(), value.dynamicBeans());
		}

		private Map<Long, String> visitDynamic(DynamicDef d) {
			var cached = dynamicBeans.get(d);
			if (cached != null)
				return cached;
			definitions.register(d);
			var map = new HashMap<Long, String>();
			var targets = new ArrayList<BeanDef>();
			d.persistentIndex().forEach((wireId, bean) -> {
				map.put(wireId, bean.name);
				targets.add(bean);
			});
			var frozen = Map.copyOf(map);
			dynamicBeans.put(d, frozen);
			for (var bean : targets)
				visitBean(bean);
			return frozen;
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
