package Zeze.Metadata;

import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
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
		registerExtensions(List.of(new Schema.Extension(this, candidate)));
	}

	public static void registerExtensions(List<Schema.Extension> definitions) {
		var additions = new IdentityHashMap<DynamicRegistry, LinkedHashSet<BeanDef>>();
		// Class initialization and user factories can re-enter registration.
		for (var extension : definitions) {
			var target = extension.target();
			if (!target.extensible())
				throw new IllegalArgumentException("Closed dynamic " + target.name());
			var b = extension.candidate();
			if (b.typeId == 0 || !target.schema.accepts(b.factories))
				throw new IllegalArgumentException("Invalid candidate " + b.name + " in " + target.name());
			var existing = target.index().find(b.typeId);
			if (existing == b)
				continue;
			if (existing != null)
				throw new IllegalStateException("Duplicate candidate " + target.name() + " typeId=" + b.typeId);
			var pendingBeans = additions.computeIfAbsent(target, ignored -> new LinkedHashSet<>());
			if (!pendingBeans.add(b))
				continue;
			if (target.schema.supportsBean() && b.factories instanceof HasBean f)
				f.bean().checked(b.typeId);
			if (target.schema.supportsData() && b.factories instanceof HasData f)
				f.data().checked(b.typeId);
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
		return index().create(id);
	}

	public @Nullable Data createData(long id) {
		return index().createData(id);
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
		var bean = index().createBeanByClassName(className);
		if (bean != null)
			return bean;
		throw new IllegalArgumentException(schema.name() + ": unknown class " + className);
	}
}
