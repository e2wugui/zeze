package Zeze.Metadata;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import Zeze.Metadata.Schema.BeanDef;
import Zeze.Metadata.Schema.DynamicDef;
import Zeze.Metadata.Schema.HasBean;
import Zeze.Metadata.Schema.HasData;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Transaction.TypedSerializable;
import org.jspecify.annotations.Nullable;

/** One runtime registry per generated wrapper, shared by Bean and Data. */
public final class DynamicRegistry {
	final DynamicDef schema;
	private volatile @Nullable DynamicIndex current;

	public DynamicRegistry(DynamicDef schema) {
		this.schema = schema;
	}

	public String name() {
		return schema.name();
	}

	public boolean extensible() {
		return schema.extensible();
	}

	private DynamicIndex index() {
		var index = current;
		if (index != null)
			return index;
		// Resolve class literals outside the writer lock. Never overwrite a concurrent extension.
		var initial = schema.staticIndex();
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
		var additions = new IdentityHashMap<DynamicRegistry, List<BeanDef>>();
		// Class initialization and user factories can re-enter registration.
		for (var extension : definitions) {
			var target = extension.target();
			if (!target.extensible())
				throw new IllegalArgumentException("Closed dynamic " + target.name());
			var b = extension.candidate();
			var existing = target.index().find(b.typeId);
			if (existing == b)
				continue;
			if (existing != null)
				throw new IllegalStateException("Duplicate candidate " + target.name() + " typeId=" + b.typeId);
			if (b.factories instanceof HasBean f)
				f.bean().checked(b.typeId);
			if (b.factories instanceof HasData f)
				f.data().checked(b.typeId);
			additions.computeIfAbsent(target, ignored -> new ArrayList<>()).add(b);
		}
		if (additions.isEmpty())
			return;
		synchronized (DynamicRegistry.class) {
			// 工厂重入或并发注册可能已更新索引。基于最新版本整批构建，全部成功后再发布。
			var pending = new IdentityHashMap<DynamicRegistry, DynamicIndex>();
			additions.forEach((target, beans) -> pending.put(target, new DynamicIndex(target.index(), beans)));
			pending.forEach((target, index) -> target.current = index);
		}
	}

	public long id(TypedSerializable value) {
		return index().id(value);
	}

	public @Nullable Bean create(long id) {
		var b = index().find(id);
		return b != null && b.factories instanceof HasBean f ? f.bean().checked(b.typeId) : null;
	}

	public @Nullable Data createData(long id) {
		var b = index().find(id);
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
		var b = index().findBeanByClassName(className);
		if (b != null && b.factories instanceof HasBean f)
			return f.bean().checked(b.typeId);
		throw new IllegalArgumentException(schema.name() + ": unknown class " + className);
	}
}
