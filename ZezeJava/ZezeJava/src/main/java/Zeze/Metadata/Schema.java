package Zeze.Metadata;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Supplier;
import Zeze.IModule;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Transaction.Table;
import Zeze.Transaction.TableDynamic;
import Zeze.Transaction.TypedSerializable;
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/** Immutable generated definitions. References are resolved lazily from class literals. */
public final class Schema {
	private enum BuildState {
		NEW, BUILDING, BUILT
	}

	private static volatile BuildState buildState = BuildState.NEW;

	private Schema() {
	}

	// ---- Public static entry points ----

	public static <T extends Bean> BeanBuilder bean(Class<T> type, long typeId, Supplier<T> create) {
		return new BeanBuilder(type.getName(), typeId, new BeanOnly(new Factory<>(type, create)));
	}

	public static <T extends Bean, D extends Data> BeanBuilder bean(
			Class<T> type, long typeId, Supplier<T> create, Class<D> dataType, Supplier<D> dataCreate) {
		return new BeanBuilder(type.getName(), typeId,
				new BeanData(new Factory<>(type, create), new Factory<>(dataType, dataCreate)));
	}

	public static <D extends Data> BeanBuilder dataBean(Class<D> type, long typeId, Supplier<D> create) {
		return new BeanBuilder(type.getName(), typeId, new DataOnly(new Factory<>(type, create)));
	}

	public static BeanBuilder key(Class<?> type) {
		return new BeanBuilder(type.getName(), 0L, Key.INSTANCE);
	}

	public static DynamicBuilder dynamicBeanOnly(String name) {
		return new DynamicBuilder(name, DynamicKind.BEAN);
	}

	public static DynamicBuilder dynamicDataOnly(String name) {
		return new DynamicBuilder(name, DynamicKind.DATA);
	}

	public static DynamicBuilder dynamicBeanData(String name) {
		return new DynamicBuilder(name, DynamicKind.BEAN_DATA);
	}

	public static TableDef table(String key, Class<? extends Bean> value) {
		return table(key, value, 0);
	}

	public static TableDef table(String key, Class<? extends Bean> value, int version) {
		return new TableDef(new Scalar(key), value, version);
	}

	public static TableDef table(Class<?> key, Class<? extends Bean> value) {
		return table(key, value, 0);
	}

	public static TableDef table(Class<?> key, Class<? extends Bean> value, int version) {
		return new TableDef(new Ref(key), value, version);
	}

	static final class DefinitionIndex {
		private final HashMap<String, Definition> byName = new HashMap<>();
		private final LongHashMap<BeanDef> beansByTypeId = new LongHashMap<>();

		boolean register(Definition def) {
			var old = byName.putIfAbsent(def.name(), def);
			if (old == def)
				return false;
			if (old != null)
				throw new IllegalStateException("Conflicting schema definition " + def.name());
			if (def instanceof BeanDef bean && hasTypeId(bean))
				checkTypeId(bean, beansByTypeId.putIfAbsent(bean.typeId, bean));
			return true;
		}

		private static boolean hasTypeId(BeanDef bean) {
			return !(bean.factories instanceof Key);
		}

		void checkAgainst(DefinitionIndex installed, SchemaSnapshot.Builder current) {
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

		void install(DefinitionIndex additions) {
			byName.putAll(additions.byName);
			beansByTypeId.putAll(additions.beansByTypeId);
		}

		private static void checkTypeId(BeanDef bean, @Nullable BeanDef other) {
			if (other != null)
				throw new IllegalStateException("Conflicting typeId " + bean.typeId
						+ " for " + bean.name + " and " + other.name);
		}
	}

	/** 同一份框架类共享一次链接。由部署入口组合所有应用和组件的声明。 */
	public static Builder builder() {
		return new Builder();
	}

	public static final class Builder {
		private final ModuleBuilder declarations = module();

		private Builder() {
		}

		public Builder modules(Class<?>... moduleClasses) {
			for (var type : moduleClasses)
				addModule(type);
			return this;
		}

		public Builder modules(Iterable<? extends IModule> modules) {
			for (var module : modules)
				addModule(module.getClass());
			return this;
		}

		private void addModule(Class<?> type) {
			var def = moduleDefOf(type);
			if (def != null)
				include(def);
		}

		public Builder include(ModuleDef module) {
			declarations.include(module);
			return this;
		}

		public Builder extend(DynamicDef target, BeanDef... candidates) {
			declarations.extend(target, candidates);
			return this;
		}

		public void build() {
			// 只在取得构建资格时加锁，类初始化和用户工厂调用均在锁外执行。
			synchronized (Schema.class) {
				switch (buildState) {
				case NEW -> buildState = BuildState.BUILDING;
				case BUILDING -> throw new IllegalStateException("Schema build already in progress");
				case BUILT -> throw new IllegalStateException("Schema already built");
				}
			}
			try {
				link(declarations.build());
				buildState = BuildState.BUILT;
			} finally {
				if (buildState == BuildState.BUILDING)
					buildState = BuildState.NEW;
			}
		}

		private static void link(ModuleDef module) {
			var groups = new IdentityHashMap<DynamicDef, LinkedHashSet<BeanDef>>();
			for (var extension : module.extensions) {
				var target = extension.target;
				if (!target.extensible)
					throw new IllegalArgumentException("Closed dynamic " + target.name);
				groups.computeIfAbsent(target, ignored -> new LinkedHashSet<>()).add(extension.candidate);
			}
			var pending = new ArrayList<DynamicDef.Index>(groups.size());
			var definitions = new DefinitionIndex();
			groups.forEach((target, candidates) -> {
				definitions.register(target);
				var index = new DynamicDef.Index(target.index(), candidates);
				index.forEach((id, bean) -> definitions.register(bean));
				pending.add(index);
			});
			// 校验、工厂调用和分配全部完成后才开始安装，失败重试不会带入上次的候选。
			pending.forEach(index -> index.schema.index = index);
		}
	}

	/** 只组合局部声明，不发布到全局索引。 */
	public static ModuleBuilder module() {
		return new ModuleBuilder();
	}

	public record Extension(DynamicDef target, BeanDef candidate) {
	}

	public record ModuleDef(List<Extension> extensions) {
		public ModuleDef {
			extensions = List.copyOf(extensions);
		}
	}

	// ---- Public builders ----

	public static final class ModuleBuilder {
		private final ArrayList<Extension> extensions = new ArrayList<>();

		private ModuleBuilder() {
		}

		public ModuleBuilder include(ModuleDef module) {
			extensions.addAll(module.extensions);
			return this;
		}

		public ModuleBuilder extend(DynamicDef target, BeanDef... candidates) {
			if (candidates.length == 0)
				throw new IllegalArgumentException("Empty extension of " + target.name());
			for (var candidate : candidates)
				extensions.add(new Extension(target, candidate));
			return this;
		}

		public ModuleDef build() {
			return new ModuleDef(extensions);
		}
	}

	// 有意保留 String（内置类型）与 Class（具名定义）的组合重载，让生成代码直接传字面量，
	// 无需构造 TypeRef，同时由编译器检查参数类型。
	public static final class BeanBuilder {
		private final String name;
		private final long typeId;
		private final Factories factories;
		private final ArrayList<FieldDef> fields = new ArrayList<>();

		private BeanBuilder(String name, long typeId, Factories factories) {
			this.name = name;
			this.typeId = typeId;
			this.factories = factories;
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
			return field(id, name, new CollectionRef(BuiltinType.LIST.wireName, new Scalar(value)));
		}

		public BeanBuilder list(int id, String name, Class<?> value) {
			return field(id, name, new CollectionRef(BuiltinType.LIST.wireName, new Ref(value)));
		}

		public BeanBuilder set(int id, String name, String value) {
			return field(id, name, new CollectionRef(BuiltinType.SET.wireName, new Scalar(value)));
		}

		public BeanBuilder set(int id, String name, Class<?> value) {
			return field(id, name, new CollectionRef(BuiltinType.SET.wireName, new Ref(value)));
		}

		public BeanBuilder array(int id, String name, String value) {
			return field(id, name, new CollectionRef(BuiltinType.ARRAY.wireName, new Scalar(value)));
		}

		public BeanBuilder map(int id, String name, String key, String value) {
			return field(id, name, new MapRef(BuiltinType.MAP.wireName, new Scalar(key), new Scalar(value)));
		}

		public BeanBuilder map(int id, String name, String key, Class<?> value) {
			return field(id, name, new MapRef(BuiltinType.MAP.wireName, new Scalar(key), new Ref(value)));
		}

		public BeanBuilder map(int id, String name, Class<?> key, String value) {
			return field(id, name, new MapRef(BuiltinType.MAP.wireName, new Ref(key), new Scalar(value)));
		}

		public BeanBuilder map(int id, String name, Class<?> key, Class<?> value) {
			return field(id, name, new MapRef(BuiltinType.MAP.wireName, new Ref(key), new Ref(value)));
		}

		public BeanBuilder sortedMap(int id, String name, String key, String value) {
			return field(id, name, new MapRef(BuiltinType.SORTED_MAP.wireName, new Scalar(key), new Scalar(value)));
		}

		public BeanBuilder sortedMap(int id, String name, String key, Class<?> value) {
			return field(id, name, new MapRef(BuiltinType.SORTED_MAP.wireName, new Scalar(key), new Ref(value)));
		}

		public BeanBuilder sortedMap(int id, String name, Class<?> key, String value) {
			return field(id, name, new MapRef(BuiltinType.SORTED_MAP.wireName, new Ref(key), new Scalar(value)));
		}

		public BeanBuilder sortedMap(int id, String name, Class<?> key, Class<?> value) {
			return field(id, name, new MapRef(BuiltinType.SORTED_MAP.wireName, new Ref(key), new Ref(value)));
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
			return new BeanDef(name, typeId, factories, fields);
		}
	}

	private enum DynamicKind {
		BEAN, DATA, BEAN_DATA;

		boolean accepts(Factories factories) {
			return switch (this) {
				case BEAN -> factories instanceof HasBean;
				case DATA -> factories instanceof HasData;
				case BEAN_DATA -> factories instanceof BeanData;
			};
		}
	}

	public static final class DynamicBuilder {
		private final String name;
		private final DynamicKind kind;
		private boolean open;
		private final ArrayList<Candidate> candidates = new ArrayList<>();

		private DynamicBuilder(String name, DynamicKind kind) {
			this.name = name;
			this.kind = kind;
		}

		public DynamicBuilder extensible() {
			open = true;
			return this;
		}

		public DynamicBuilder candidate(long wireId, Class<? extends TypedSerializable> target) {
			candidates.add(new Candidate(wireId, target));
			return this;
		}

		public DynamicDef build() {
			return new DynamicDef(name, open, kind, candidates);
		}
	}

	// ---- Public immutable definitions ----

	public static final class BeanDef implements Definition {
		final String name;
		final long typeId;
		final Factories factories;
		final List<FieldDef> fields;

		BeanDef(String name, long typeId, Factories factories, List<FieldDef> fields) {
			this.name = name;
			this.typeId = typeId;
			this.factories = factories;
			var copy = List.copyOf(fields);
			if (copy.size() > 1) {
				var seen = HashSet.<Integer>newHashSet(copy.size());
				for (var field : copy) {
					if (!seen.add(field.id()))
						throw new IllegalStateException("Duplicate field " + name + "." + field.id());
				}
			}
			this.fields = copy;
		}

		@Override
		public String name() {
			return name;
		}
	}

	/** 生成的 Bean 和 Data 包装类共享同一个定义，运行时查找和持久化装配共用候选索引。 */
	public static final class DynamicDef implements Definition {
		private final String name;
		private final boolean extensible;
		private final DynamicKind kind;
		private final List<Candidate> candidates;
		private volatile @Nullable Index index;

		private DynamicDef(String name, boolean extensible, DynamicKind kind, List<Candidate> candidates) {
			this.name = name;
			this.extensible = extensible;
			this.kind = kind;
			this.candidates = List.copyOf(candidates);
		}

		@Override
		public String name() {
			return name;
		}

		public boolean extensible() {
			return extensible;
		}

		public long id(TypedSerializable value) {
			return index().id(value);
		}

		public @Nullable Bean create(long id) {
			return index().create(id);
		}

		public @Nullable Data createData(long id) {
			return index().createData(id);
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
			var bean = index().createBeanByClassName(className);
			if (bean != null)
				return bean;
			throw new IllegalArgumentException(name + ": unknown class " + className);
		}

		private Index index() {
			var current = index;
			if (current != null)
				return current;
			// 类初始化可能重入查询，先在锁外解析。链接先取得静态索引再替换，迟到的初始化不能覆盖它。
			var initial = new Index(this);
			synchronized (this) {
				if (index == null)
					index = initial;
				return index;
			}
		}

		Index persistentIndex() {
			if (extensible && buildState != BuildState.BUILT)
				throw new IllegalStateException("Call Schema.builder().build() before persisting open dynamic " + name);
			return index();
		}

		/** 构造完成后只读。全局链接在静态索引的副本上校验。 */
		static final class Index {
			private record Entry(long wireId, BeanDef bean,
								   @Nullable Factory<? extends Bean> beanFactory,
								   @Nullable Factory<? extends Data> dataFactory) {
			}

			private final DynamicDef schema;
			private final LongHashMap<Entry> byId;
			private final IdentityHashMap<Class<?>, Entry> byClass;
			private volatile @Nullable HashMap<String, Entry> byClassName;

			private Index(DynamicDef schema) {
				this.schema = schema;
				byId = new LongHashMap<>();
				byClass = new IdentityHashMap<>();
				for (var c : schema.candidates)
					add(c.wireId(), requireStatic(c.target(), "SCHEMA", BeanDef.class));
			}

			private Index(Index base, Collection<BeanDef> extensions) {
				schema = base.schema;
				byId = new LongHashMap<>(base.byId);
				byClass = new IdentityHashMap<>(base.byClass);
				for (var bean : extensions) {
					var existing = byId.get(bean.typeId);
					if (existing != null && existing.bean == bean)
						continue;
					add(bean.typeId, bean);
					create(bean.typeId);
					createData(bean.typeId);
				}
			}

			private void add(long id, BeanDef b) {
				if (id == 0 || b.typeId == 0 || schema.extensible && id != b.typeId
						|| !schema.kind.accepts(b.factories))
					throw new IllegalArgumentException("Invalid candidate " + b.name + " in " + schema.name());
				var beanFactory = schema.kind != DynamicKind.DATA && b.factories instanceof HasBean bf ? bf.bean() : null;
				var dataFactory = schema.kind != DynamicKind.BEAN && b.factories instanceof HasData df ? df.data() : null;
				var entry = new Entry(id, b, beanFactory, dataFactory);
				if (byId.putIfAbsent(id, entry) != null
						|| beanFactory != null && byClass.putIfAbsent(beanFactory.type(), entry) != null
						|| dataFactory != null && byClass.putIfAbsent(dataFactory.type(), entry) != null)
					throw new IllegalStateException("Duplicate candidate " + schema.name() + " typeId=" + id);
			}

			@Nullable Bean create(long wireId) {
				var entry = byId.get(wireId);
				return entry != null && entry.beanFactory != null ? entry.beanFactory.checked(entry.bean.typeId) : null;
			}

			@Nullable Data createData(long wireId) {
				var entry = byId.get(wireId);
				return entry != null && entry.dataFactory != null ? entry.dataFactory.checked(entry.bean.typeId) : null;
			}

			long id(TypedSerializable value) {
				var entry = byClass.get(value.getClass());
				if (entry == null || entry.bean.typeId != value.typeId())
					throw new IllegalArgumentException("Undeclared " + value.getClass().getName() + " in " + schema.name());
				return entry.wireId;
			}

			@Nullable Bean createBeanByClassName(String className) {
				var index = byClassName;
				if (index == null) {
					index = new HashMap<>();
					for (var it = byId.iterator(); it.moveToNext(); ) {
						var entry = it.value();
						if (entry.beanFactory != null)
							index.putIfAbsent(entry.beanFactory.type().getName(), entry);
					}
					byClassName = index;
				}
				var entry = index.get(className);
				return entry != null && entry.beanFactory != null ? entry.beanFactory.checked(entry.bean.typeId) : null;
			}

			void forEach(LongHashMap.LongObjectConsumer<BeanDef> visitor) {
				byId.foreach((id, entry) -> visitor.accept(id, entry.bean));
			}
		}
	}

	public static final class TableDef {
		final SimpleRef key;
		final Class<? extends Bean> value;
		final int version;

		TableDef(SimpleRef key, Class<? extends Bean> value, int version) {
			this.key = key;
			this.value = value;
			this.version = version;
		}
	}

	// ---- Internal implementation ----

	sealed interface TypeRef permits SimpleRef, CollectionRef, MapRef, GridRef {
	}

	sealed interface SimpleRef extends TypeRef permits Scalar, Ref {
	}

	record Scalar(String name) implements SimpleRef {
	}

	record Ref(Class<?> target) implements SimpleRef {
	}

	record CollectionRef(String name, SimpleRef value) implements TypeRef {
	}

	record MapRef(String name, SimpleRef key, SimpleRef value) implements TypeRef {
	}

	record GridRef(SimpleRef rowKey, SimpleRef colKey, SimpleRef value) implements TypeRef {
	}

	sealed interface Definition permits BeanDef, DynamicDef {
		String name();
	}

	record FieldDef(int id, String name, TypeRef type) {
	}

	sealed interface Factories {
	}

	sealed interface HasBean extends Factories {
		Factory<? extends Bean> bean();
	}

	sealed interface HasData extends Factories {
		Factory<? extends Data> data();
	}

	enum Key implements Factories {
		INSTANCE
	}

	record BeanOnly(Factory<? extends Bean> bean) implements HasBean {
	}

	record DataOnly(Factory<? extends Data> data) implements HasData {
	}

	record BeanData(Factory<? extends Bean> bean, Factory<? extends Data> data) implements HasBean, HasData {
	}

	record Factory<T extends TypedSerializable>(Class<T> type, Supplier<T> create) {
		T checked(long id) {
			var value = create.get();
			if (value == null || value.getClass() != type || value.typeId() != id)
				throw new IllegalStateException("Invalid dynamic factory " + type + " typeId=" + id);
			return value;
		}
	}

	record Candidate(long wireId, Class<? extends TypedSerializable> target) {
	}

	private static <T> @Nullable T findStatic(Class<?> type, String name, Class<T> expected) {
		try {
			var field = type.getField(name);
			int modifiers = field.getModifiers();
			if (Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers)) {
				var value = field.get(null);
				if (expected.isInstance(value))
					return expected.cast(value);
			}
			throw new IllegalStateException("Expected public static final " + expected.getSimpleName()
					+ " " + name + " on " + type.getName());
		} catch (NoSuchFieldException ignored) {
			return null;
		} catch (IllegalAccessException e) {
			throw new IllegalStateException("Cannot read " + name + " on " + type.getName(), e);
		}
	}

	static <T> T requireStatic(Class<?> type, String name, Class<T> expected) {
		var def = findStatic(type, name, expected);
		if (def == null)
			throw new IllegalStateException("Missing public static final " + expected.getSimpleName()
					+ " " + name + " on " + type.getName());
		return def;
	}

	/** Only the original template determines structure. Names and configuration belong to the actual tables. */
	public static @Nullable TableDef tableDefOf(Table table) {
		while (table instanceof TableDynamic<?, ?> dynamic)
			table = dynamic.getTemplate();
		return findStatic(table.getClass(), "SCHEMA", TableDef.class);
	}

	public static @Nullable ModuleDef moduleDefOf(Class<?> moduleClass) {
		var def = findStatic(moduleClass, "SCHEMA", ModuleDef.class);
		if (def == null) {
			// getField 只查公开字段，避免误把不可见的声明当作无元数据模块。
			try {
				moduleClass.getDeclaredField("SCHEMA");
				throw new IllegalStateException("Expected public static final ModuleDef SCHEMA on " + moduleClass.getName());
			} catch (NoSuchFieldException ignored) {
				return null;
			}
		}
		return def;
	}
}
