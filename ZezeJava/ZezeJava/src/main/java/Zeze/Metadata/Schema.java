package Zeze.Metadata;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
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

	// 发布后不再写入。构建资格与查询分离，类初始化和用户工厂执行期间不持锁。
	private record Links(Map<DynamicDef, DynamicIndex> indexes, Map<String, Definition> names) {
	}

	private static final AtomicBoolean building = new AtomicBoolean();
	private static volatile @Nullable Links links;

	static boolean registerName(Map<String, Definition> names, Definition def) {
		var old = names.putIfAbsent(def.name(), def);
		if (old != null && old != def)
			throw new IllegalStateException("Conflicting schema definition " + def.name());
		return old == null;
	}

	static void checkTypeId(BeanDef bean, @Nullable BeanDef other) {
		if (other != null)
			throw new IllegalStateException("Conflicting typeId " + bean.typeId
					+ " for " + bean.name + " and " + other.name);
	}

	static void checkLinkedDefinition(Definition def) {
		var linked = links;
		if (linked != null && linked.names.getOrDefault(def.name(), def) != def)
			throw new IllegalStateException("Conflicting schema definition " + def.name());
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

		public Builder extend(DynamicRegistry target, BeanDef... candidates) {
			declarations.extend(target, candidates);
			return this;
		}

		public void build() {
			if (!building.compareAndSet(false, true))
				throw new IllegalStateException("Schema build already in progress");
			try {
				if (links != null)
					throw new IllegalStateException("Schema already built");
				links = link(declarations.build());
			} finally {
				building.set(false);
			}
		}

		private static Links link(ModuleDef module) {
			var groups = new IdentityHashMap<DynamicDef, LinkedHashSet<BeanDef>>();
			for (var extension : module.extensions) {
				var target = extension.target.schema;
				if (!target.extensible)
					throw new IllegalArgumentException("Closed dynamic " + target.name);
				groups.computeIfAbsent(target, ignored -> new LinkedHashSet<>()).add(extension.candidate);
			}
			var indexes = new IdentityHashMap<DynamicDef, DynamicIndex>();
			var names = new HashMap<String, Definition>();
			var byTypeId = new LongHashMap<BeanDef>();
			groups.forEach((target, candidates) -> {
				registerName(names, target);
				var index = new DynamicIndex(target.staticIndex(), candidates);
				index.forEach((id, bean) -> {
					if (registerName(names, bean))
						checkTypeId(bean, byTypeId.putIfAbsent(bean.typeId, bean));
				});
				indexes.put(target, index);
			});
			return new Links(Collections.unmodifiableMap(indexes), Map.copyOf(names));
		}
	}

	/** 只组合局部声明，不发布到全局索引。 */
	public static ModuleBuilder module() {
		return new ModuleBuilder();
	}

	public record Extension(DynamicRegistry target, BeanDef candidate) {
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

		public ModuleBuilder extend(DynamicRegistry target, BeanDef... candidates) {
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

	public static final class DynamicDef implements Definition {
		private final String name;
		private final boolean extensible;
		private final DynamicKind kind;
		private final List<Candidate> candidates;
		private volatile @Nullable DynamicIndex staticIndex;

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

		List<Candidate> candidates() {
			return candidates;
		}

		DynamicIndex index() {
			if (extensible) {
				var linked = links;
				if (linked != null) {
					var index = linked.indexes.get(this);
					if (index != null)
						return index;
				}
			}
			return staticIndex();
		}

		DynamicIndex persistentIndex() {
			if (extensible && links == null)
				throw new IllegalStateException("Call Schema.builder().build() before persisting open dynamic " + name);
			return index();
		}

		// 仅缓存声明中的候选。类初始化可能重入查询，先在锁外解析，再发布完整索引。
		DynamicIndex staticIndex() {
			var index = staticIndex;
			if (index != null)
				return index;
			var initial = new DynamicIndex(this);
			synchronized (this) {
				if (staticIndex == null)
					staticIndex = initial;
				return staticIndex;
			}
		}

		boolean accepts(Factories factories) {
			return kind.accepts(factories);
		}

		boolean supportsBean() {
			return kind != DynamicKind.DATA;
		}

		boolean supportsData() {
			return kind != DynamicKind.BEAN;
		}
	}

	public static final class TableDef {
		final TypeRef key;
		final Class<? extends Bean> value;
		final int version;

		TableDef(TypeRef key, Class<? extends Bean> value, int version) {
			this.key = key;
			this.value = value;
			this.version = version;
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
