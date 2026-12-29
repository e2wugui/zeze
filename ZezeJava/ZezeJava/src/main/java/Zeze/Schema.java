package Zeze;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Transaction.Table;
import Zeze.Transaction.TableDynamic;
import Zeze.Transaction.TypedSerializable;
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/** Immutable generated definitions. References are resolved lazily from class literals. */
public final class Schema {
	private Schema() {
	}

	// ---- Public static entry points ----

	public static <T extends Bean> BeanBuilder bean(Class<T> type, long typeId, Supplier<T> create) {
		return new BeanBuilder(type.getName(), false, typeId, new Factory(type, create), null);
	}

	public static <D extends Data> BeanBuilder dataBean(Class<D> type, long typeId, Supplier<D> create) {
		return new BeanBuilder(type.getName(), false, typeId, null, new Factory(type, create));
	}

	public static BeanBuilder key(Class<?> type) {
		return new BeanBuilder(type.getName(), true, 0L, null, null);
	}

	public static DynamicBuilder dynamic(String name) {
		return new DynamicBuilder(name);
	}

	public static TableDef table(String key, Class<? extends Bean> value) {
		return table(key, value, 0);
	}

	public static TableDef table(String key, Class<? extends Bean> value, int version) {
		return new TableDef(new Scalar(key), new Ref(value), version);
	}

	public static TableDef table(Class<?> key, Class<? extends Bean> value) {
		return table(key, value, 0);
	}

	public static TableDef table(Class<?> key, Class<? extends Bean> value, int version) {
		return new TableDef(new Ref(key), new Ref(value), version);
	}

	public static ExtensionDef extend(DynamicDef target, BeanDef candidate) {
		return new ExtensionDef(target, candidate);
	}

	public static ModuleBuilder module(String name) {
		return new ModuleBuilder(name);
	}

	public static List<ExtensionDef> extensionsOf(Class<?>... modules) {
		var result = new ArrayList<ExtensionDef>();
		for (var module : modules)
			result.addAll(requireSchema(module, ModuleDef.class).extensions());
		return List.copyOf(result);
	}

	public record ModuleDef(String name, List<Class<? extends Table>> tables, List<Extension> declarations) {
		public ModuleDef {
			tables = List.copyOf(tables);
			declarations = List.copyOf(declarations);
		}

		public List<ExtensionDef> extensions() {
			var result = new ArrayList<ExtensionDef>();
			for (var declaration : declarations) {
				var target = requireSchema(declaration.target, DynamicDef.class);
				for (var candidate : declaration.candidates)
					result.add(Schema.extend(target, beanDefOf(candidate)));
			}
			return List.copyOf(result);
		}
	}

	public record Extension(Class<?> target, List<Class<? extends TypedSerializable>> candidates) {
		public Extension {
			candidates = List.copyOf(candidates);
			if (candidates.isEmpty())
				throw new IllegalArgumentException("Empty extension of " + target.getName());
		}
	}

	public static final class ModuleBuilder {
		private final String name;
		private final ArrayList<Class<? extends Table>> tables = new ArrayList<>();
		private final ArrayList<Extension> extensions = new ArrayList<>();

		private ModuleBuilder(String name) {
			this.name = name;
		}

		public ModuleBuilder table(Class<? extends Table> type) {
			tables.add(type);
			return this;
		}

		@SafeVarargs
		public final ModuleBuilder extend(Class<?> target, Class<? extends TypedSerializable>... candidates) {
			extensions.add(new Extension(target, List.of(candidates)));
			return this;
		}

		public ModuleDef build() {
			return new ModuleDef(name, tables, extensions);
		}
	}

	// ---- Public builders ----

	public static final class BeanBuilder {
		private final String name;
		private final boolean key;
		private final long typeId;
		private final @Nullable Factory bean;
		private @Nullable Factory data;
		private final ArrayList<FieldDef> fields = new ArrayList<>();

		private BeanBuilder(String name, boolean key, long typeId, @Nullable Factory bean, @Nullable Factory data) {
			this.name = name;
			this.key = key;
			this.typeId = typeId;
			this.bean = bean;
			this.data = data;
		}

		public <D extends Data> BeanBuilder data(Class<D> type, Supplier<D> create) {
			data = new Factory(type, create);
			return this;
		}

		public BeanBuilder field(int id, String name, String scalarType) {
			return field(id, name, new Scalar(scalarType));
		}

		public BeanBuilder field(int id, String name, Class<?> target) {
			return field(id, name, new Ref(target));
		}

		private BeanBuilder field(int id, String name, TypeRef type) {
			fields.add(new FieldDef(id, name, type));
			return this;
		}

		public BeanBuilder list(int id, String name, String value) {
			return field(id, name, new CollectionRef("list", new Scalar(value)));
		}

		public BeanBuilder list(int id, String name, Class<?> value) {
			return field(id, name, new CollectionRef("list", new Ref(value)));
		}

		public BeanBuilder set(int id, String name, String value) {
			return field(id, name, new CollectionRef("set", new Scalar(value)));
		}

		public BeanBuilder set(int id, String name, Class<?> value) {
			return field(id, name, new CollectionRef("set", new Ref(value)));
		}

		public BeanBuilder array(int id, String name, String value) {
			return field(id, name, new CollectionRef("array", new Scalar(value)));
		}

		public BeanBuilder map(int id, String name, String key, String value) {
			return field(id, name, new MapRef("map", new Scalar(key), new Scalar(value)));
		}

		public BeanBuilder map(int id, String name, String key, Class<?> value) {
			return field(id, name, new MapRef("map", new Scalar(key), new Ref(value)));
		}

		public BeanBuilder map(int id, String name, Class<?> key, String value) {
			return field(id, name, new MapRef("map", new Ref(key), new Scalar(value)));
		}

		public BeanBuilder map(int id, String name, Class<?> key, Class<?> value) {
			return field(id, name, new MapRef("map", new Ref(key), new Ref(value)));
		}

		public BeanBuilder sortedMap(int id, String name, String key, String value) {
			return field(id, name, new MapRef("sortedmap", new Scalar(key), new Scalar(value)));
		}

		public BeanBuilder sortedMap(int id, String name, String key, Class<?> value) {
			return field(id, name, new MapRef("sortedmap", new Scalar(key), new Ref(value)));
		}

		public BeanBuilder sortedMap(int id, String name, Class<?> key, String value) {
			return field(id, name, new MapRef("sortedmap", new Ref(key), new Scalar(value)));
		}

		public BeanBuilder sortedMap(int id, String name, Class<?> key, Class<?> value) {
			return field(id, name, new MapRef("sortedmap", new Ref(key), new Ref(value)));
		}

		public BeanBuilder gtable(int id, String name, String rowKey, String colKey, String value) {
			return field(id, name, new GridRef(new Scalar(rowKey), new Scalar(colKey), new Scalar(value)));
		}

		public BeanBuilder gtable(int id, String name, String rowKey, String colKey, Class<?> value) {
			return field(id, name, new GridRef(new Scalar(rowKey), new Scalar(colKey), new Ref(value)));
		}

		public BeanBuilder gtable(int id, String name, String rowKey, Class<?> colKey, String value) {
			return field(id, name, new GridRef(new Scalar(rowKey), new Ref(colKey), new Scalar(value)));
		}

		public BeanBuilder gtable(int id, String name, String rowKey, Class<?> colKey, Class<?> value) {
			return field(id, name, new GridRef(new Scalar(rowKey), new Ref(colKey), new Ref(value)));
		}

		public BeanBuilder gtable(int id, String name, Class<?> rowKey, String colKey, String value) {
			return field(id, name, new GridRef(new Ref(rowKey), new Scalar(colKey), new Scalar(value)));
		}

		public BeanBuilder gtable(int id, String name, Class<?> rowKey, String colKey, Class<?> value) {
			return field(id, name, new GridRef(new Ref(rowKey), new Scalar(colKey), new Ref(value)));
		}

		public BeanBuilder gtable(int id, String name, Class<?> rowKey, Class<?> colKey, String value) {
			return field(id, name, new GridRef(new Ref(rowKey), new Ref(colKey), new Scalar(value)));
		}

		public BeanBuilder gtable(int id, String name, Class<?> rowKey, Class<?> colKey, Class<?> value) {
			return field(id, name, new GridRef(new Ref(rowKey), new Ref(colKey), new Ref(value)));
		}

		public BeanDef build() {
			return new BeanDef(name, key, typeId, bean, data, fields);
		}
	}

	public static final class DynamicBuilder {
		private final String name;
		private boolean open;
		private boolean hasBean;
		private boolean hasData;
		private final ArrayList<Candidate> candidates = new ArrayList<>();

		private DynamicBuilder(String name) {
			this.name = name;
		}

		public DynamicBuilder extensible() {
			open = true;
			return this;
		}

		public DynamicBuilder bean() {
			hasBean = true;
			return this;
		}

		public DynamicBuilder data() {
			hasData = true;
			return this;
		}

		public DynamicBuilder candidate(long wireId, Class<? extends TypedSerializable> target) {
			candidates.add(new Candidate(wireId, target));
			return this;
		}

		public DynamicDef build() {
			return new DynamicDef(name, open, hasBean, hasData, candidates);
		}
	}

	// ---- Public immutable definitions ----

	public static final class BeanDef implements Definition {
		final String name;
		final boolean key;
		final long typeId;
		final @Nullable Factory bean;
		final @Nullable Factory data;
		final List<FieldDef> fields;

		BeanDef(String name, boolean key, long typeId, @Nullable Factory bean,
				@Nullable Factory data, List<FieldDef> fields) {
			this.name = name;
			this.key = key;
			this.typeId = typeId;
			this.bean = bean;
			this.data = data;
			this.fields = List.copyOf(fields);
		}

		@Override
		public String name() {
			return name;
		}
	}

	public static final class DynamicDef implements Definition {
		private final String name;
		private final boolean open;
		private final boolean hasBean;
		private final boolean hasData;
		private final List<Candidate> candidates;
		private volatile @Nullable Index base;

		DynamicDef(String name, boolean open, boolean hasBean, boolean hasData, List<Candidate> candidates) {
			this.name = name;
			this.open = open;
			this.hasBean = hasBean;
			this.hasData = hasData;
			this.candidates = List.copyOf(candidates);
		}

		@Override
		public String name() {
			return name;
		}

		public boolean extensible() {
			return open;
		}

		Index base() {
			var index = base;
			if (index == null) {
				index = new Index();
				for (var c : candidates)
					index.add(this, c.wireId, beanDefOf(c.target));
				base = index;
			}
			return index;
		}

		private Index current() {
			var schemas = Schemas.current();
			return schemas != null ? schemas.index(this) : base();
		}

		public long id(TypedSerializable value) {
			var entry = current().byClass.get(value.getClass());
			if (entry == null || entry.bean.typeId != value.typeId())
				throw new IllegalArgumentException("Undeclared " + value.getClass().getName() + " in " + name);
			return entry.wireId;
		}

		public @Nullable Bean create(long id) {
			var b = current().byId.get(id);
			return b != null && b.bean != null ? (Bean)b.bean.checked(b.typeId) : null;
		}

		public @Nullable Data createData(long id) {
			var b = current().byId.get(id);
			return b != null && b.data != null ? (Data)b.data.checked(b.typeId) : null;
		}

		public Bean require(long id) {
			var bean = create(id);
			if (bean == null)
				throw new IllegalArgumentException(name + ": unknown typeId=" + id);
			return bean;
		}

		public Data requireData(long id) {
			var data = createData(id);
			if (data == null)
				throw new IllegalArgumentException(name + ": unknown typeId=" + id);
			return data;
		}

		public Bean requireClassName(String className) {
			for (var it = current().byId.iterator(); it.moveToNext(); ) {
				var b = it.value();
				if (b.bean != null && b.bean.type.getName().equals(className))
					return (Bean)b.bean.checked(b.typeId);
			}
			throw new IllegalArgumentException(name + ": unknown class " + className);
		}
	}

	public static final class TableDef {
		final TypeRef key;
		final TypeRef value;
		final int version;

		TableDef(TypeRef key, TypeRef value, int version) {
			this.key = key;
			this.value = value;
			this.version = version;
		}
	}

	public static final class ExtensionDef {
		final DynamicDef target;
		final BeanDef candidate;

		ExtensionDef(DynamicDef target, BeanDef candidate) {
			this.target = target;
			this.candidate = candidate;
		}
	}

	// ---- Internal implementation ----

	sealed interface TypeRef permits Scalar, Ref, CollectionRef, MapRef, GridRef {
	}

	record Scalar(String name) implements TypeRef {
	}

	record Ref(Class<?> target) implements TypeRef {
	}

	record CollectionRef(String name, TypeRef value) implements TypeRef {
	}

	record MapRef(String name, TypeRef key, TypeRef value) implements TypeRef {
	}

	record GridRef(TypeRef rowKey, TypeRef colKey, TypeRef value) implements TypeRef {
	}

	sealed interface Definition permits BeanDef, DynamicDef {
		String name();
	}

	record FieldDef(int id, String name, TypeRef type) {
	}

	record Factory(Class<? extends TypedSerializable> type, Supplier<? extends TypedSerializable> create) {
		TypedSerializable checked(long id) {
			var value = create.get();
			if (value.getClass() != type || value.typeId() != id)
				throw new IllegalStateException("Invalid dynamic factory " + type + " typeId=" + id);
			return value;
		}
	}

	record Candidate(long wireId, Class<? extends TypedSerializable> target) {
	}

	private static <T> @Nullable T findSchema(Class<?> type, Class<T> expected) {
		try {
			var field = type.getField("SCHEMA");
			int modifiers = field.getModifiers();
			if (Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers)) {
				var value = field.get(null);
				if (expected.isInstance(value))
					return expected.cast(value);
			}
			throw new IllegalStateException("Expected public static final " + expected.getSimpleName()
					+ " SCHEMA on " + type.getName());
		} catch (NoSuchFieldException ignored) {
			return null;
		} catch (IllegalAccessException e) {
			throw new IllegalStateException("Cannot read SCHEMA on " + type.getName(), e);
		}
	}

	private static <T> T requireSchema(Class<?> type, Class<T> expected) {
		var def = findSchema(type, expected);
		if (def == null)
			throw new IllegalStateException("Missing public static " + expected.getSimpleName() + " SCHEMA on " + type.getName());
		return def;
	}

	// Suffixes and dynamic tables share the definition of the original template class.
	private static final ClassValue<@Nullable TableDef> tableDefinitions = new ClassValue<>() {
		@Override
		protected @Nullable TableDef computeValue(Class<?> type) {
			return findSchema(type, TableDef.class);
		}
	};

	/** Only the original template determines structure. Names and configuration belong to the actual tables. */
	public static @Nullable TableDef tableDefOf(Table table) {
		while (table instanceof TableDynamic<?, ?> dynamic)
			table = dynamic.getTemplate();
		return tableDefinitions.get(table.getClass());
	}

	static Definition definitionOf(Class<?> type) {
		return requireSchema(type, Definition.class);
	}

	static BeanDef beanDefOf(Class<? extends TypedSerializable> type) {
		return requireSchema(type, BeanDef.class);
	}

	static final class Index {
		record Entry(long wireId, BeanDef bean) {
		}

		final LongHashMap<BeanDef> byId;
		final IdentityHashMap<Class<?>, Entry> byClass;

		Index() {
			byId = new LongHashMap<>();
			byClass = new IdentityHashMap<>();
		}

		Index(Index other) {
			byId = new LongHashMap<>(other.byId);
			byClass = new IdentityHashMap<>(other.byClass);
		}

		void add(DynamicDef target, long id, BeanDef b) {
			if (id == 0 || b.typeId == 0 || target.open && id != b.typeId
					|| target.hasBean && b.bean == null || target.hasData && b.data == null
					|| b.bean == null && b.data == null)
				throw new IllegalArgumentException("Invalid candidate " + b.name + " in " + target.name);
			var entry = new Entry(id, b);
			if (byId.putIfAbsent(id, b) != null
					|| b.bean != null && byClass.putIfAbsent(b.bean.type, entry) != null
					|| b.data != null && byClass.putIfAbsent(b.data.type, entry) != null)
				throw new IllegalStateException("Duplicate candidate " + target.name + " typeId=" + id);
		}
	}

	/** One traversal per assembly. Mark the definition before following recursive edges. */
	static final class Assembly {
		private final Schemas schemas;
		private final HashMap<String, Definition> visited = new HashMap<>();
		private final LongHashMap<BeanDef> ids = new LongHashMap<>();
		private final Map<String, Definition> extensions;

		Assembly(Schemas schemas, Map<String, Definition> extensions) {
			this.schemas = schemas;
			this.extensions = extensions;
		}

		void add(String name, TableDef table) {
			schemas.addTable(new Schemas.Table(name, visit(table.key, null), visit(table.value, null), table.version));
		}

		private String visit(TypeRef type, Schemas.@Nullable Variable field) {
			return switch (type) {
				case Scalar(var name) -> name;
				case Ref(var target) -> switch (definitionOf(target)) {
					case BeanDef b -> {
						visitBean(b);
						yield b.name;
					}
					case DynamicDef d -> {
						boolean first = mark(d);
						for (var it = schemas.index(d).byId.iterator(); it.moveToNext(); ) {
							if (field == null || field.dynamicBeans.putIfAbsent(it.key(), it.value().name) != null)
								throw new IllegalStateException("Invalid dynamic field " + d.name);
							if (first)
								visitBean(it.value());
						}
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

		private boolean mark(Definition d) {
			var old = visited.putIfAbsent(d.name(), d);
			if (old != null && old != d || extensions.getOrDefault(d.name(), d) != d)
				throw new IllegalStateException("Conflicting schema definition " + d.name());
			return old == null;
		}

		private void visitBean(BeanDef b) {
			if (!mark(b))
				return;
			if (!b.key && ids.putIfAbsent(b.typeId, b) != null)
				throw new IllegalStateException("Conflicting typeId " + b.typeId + " for " + b.name);
			var bean = new Schemas.Bean(b.name, b.key);
			schemas.addBean(bean);
			for (var f : b.fields) {
				var v = new Schemas.Variable();
				v.id = f.id;
				v.name = f.name;
				v.typeName = visit(f.type, v);
				bean.addVariable(v);
			}
		}
	}
}
