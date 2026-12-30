package Zeze.Metadata;

import java.util.IdentityHashMap;
import java.util.List;
import Zeze.Metadata.Schema.BeanDef;
import Zeze.Metadata.Schema.DynamicDef;
import Zeze.Metadata.Schema.HasBean;
import Zeze.Metadata.Schema.HasData;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Transaction.TypedSerializable;
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/** One runtime registry per generated wrapper, shared by Bean and Data. */
public final class DynamicRegistry {
	final DynamicDef schema;
	private volatile @Nullable Index current;

	public DynamicRegistry(DynamicDef schema) {
		this.schema = schema;
	}

	public String name() {
		return schema.name();
	}

	public boolean extensible() {
		return schema.extensible();
	}

	private Index index() {
		var index = current;
		if (index != null)
			return index;
		// Resolve class literals outside the writer lock. Never overwrite a concurrent extension.
		var initial = new Index();
		for (var c : schema.candidates())
			initial.add(schema, c.wireId(), Schema.requireStatic(c.target(), "SCHEMA", BeanDef.class));
		synchronized (DynamicRegistry.class) {
			if (current == null)
				current = initial;
			return current;
		}
	}

	/** Runtime only. Persistent extensions must also be declared by the project. */
	public void register(BeanDef candidate) {
		registerExtensions(List.of(new Binding(this, candidate)));
	}

	record Binding(DynamicRegistry target, BeanDef candidate) {
	}

	static void registerExtensions(List<Binding> definitions) {
		// Class initialization and user factories can re-enter registration.
		for (var extension : definitions) {
			var target = extension.target();
			if (!target.extensible())
				throw new IllegalArgumentException("Closed dynamic " + target.name());
			var b = extension.candidate();
			var existing = target.index().byId.get(b.typeId);
			if (existing == b)
				continue;
			if (existing != null)
				throw new IllegalStateException("Duplicate candidate " + target.name() + " typeId=" + b.typeId);
			if (b.factories instanceof HasBean f)
				f.bean().checked(b.typeId);
			if (b.factories instanceof HasData f)
				f.data().checked(b.typeId);
		}
		synchronized (DynamicRegistry.class) {
			var pending = new IdentityHashMap<DynamicRegistry, Index>();
			for (var extension : definitions) {
				var target = extension.target();
				var b = extension.candidate();
				var index = pending.getOrDefault(target, target.index());
				if (index.byId.get(b.typeId) != b)
					pending.computeIfAbsent(target, ignored -> new Index(index)).add(target.schema, b.typeId, b);
			}
			pending.forEach((target, index) -> target.current = index);
		}
	}

	public long id(TypedSerializable value) {
		var entry = index().byClass.get(value.getClass());
		if (entry == null || entry.bean.typeId != value.typeId())
			throw new IllegalArgumentException("Undeclared " + value.getClass().getName() + " in " + schema.name());
		return entry.wireId;
	}

	public @Nullable Bean create(long id) {
		var b = index().byId.get(id);
		return b != null && b.factories instanceof HasBean f ? f.bean().checked(b.typeId) : null;
	}

	public @Nullable Data createData(long id) {
		var b = index().byId.get(id);
		return b != null && b.factories instanceof HasData f ? f.data().checked(b.typeId) : null;
	}

	public Bean require(long id) {
		var bean = create(id);
		if (bean == null)
			throw new IllegalArgumentException(schema.name() + ": unknown typeId=" + id);
		return bean;
	}

	public Data requireData(long id) {
		var data = createData(id);
		if (data == null)
			throw new IllegalArgumentException(schema.name() + ": unknown typeId=" + id);
		return data;
	}

	public Bean requireClassName(String className) {
		for (var it = index().byId.iterator(); it.moveToNext(); ) {
			var b = it.value();
			if (b.factories instanceof HasBean f && f.bean().type().getName().equals(className))
				return f.bean().checked(b.typeId);
		}
		throw new IllegalArgumentException(schema.name() + ": unknown class " + className);
	}

	static void validate(DynamicDef target, long id, BeanDef b) {
		if (id == 0 || b.typeId == 0 || target.extensible() && id != b.typeId
				|| !target.accepts(b.factories))
			throw new IllegalArgumentException("Invalid candidate " + b.name + " in " + target.name());
	}

	private static final class Index {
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
			validate(target, id, b);
			var entry = new Entry(id, b);
			if (byId.putIfAbsent(id, b) != null
					|| b.factories instanceof HasBean bf && byClass.putIfAbsent(bf.bean().type(), entry) != null
					|| b.factories instanceof HasData df && byClass.putIfAbsent(df.data().type(), entry) != null)
				throw new IllegalStateException("Duplicate candidate " + target.name() + " typeId=" + id);
		}
	}
}
