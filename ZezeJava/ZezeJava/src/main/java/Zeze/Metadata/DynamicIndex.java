package Zeze.Metadata;

import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import Zeze.Metadata.Schema.BeanDef;
import Zeze.Metadata.Schema.DynamicDef;
import Zeze.Metadata.Schema.Factory;
import Zeze.Metadata.Schema.HasBean;
import Zeze.Metadata.Schema.HasData;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Transaction.TypedSerializable;
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/** 构造完成后只读。全局链接在静态索引的副本上校验。 */
final class DynamicIndex {
	private record IdEntry(BeanDef bean,
						   @Nullable Factory<? extends Bean> beanFactory,
						   @Nullable Factory<? extends Data> dataFactory) {
	}

	private record ClassEntry(long wireId, long expectedTypeId) {
	}

	private final DynamicDef schema;
	private final LongHashMap<IdEntry> byId;
	private final IdentityHashMap<Class<?>, ClassEntry> byClass;
	private volatile @Nullable HashMap<String, IdEntry> byClassName;

	DynamicIndex(DynamicDef schema) {
		this.schema = schema;
		byId = new LongHashMap<>();
		byClass = new IdentityHashMap<>();
		for (var c : schema.candidates())
			add(c.wireId(), Schema.requireStatic(c.target(), "SCHEMA", BeanDef.class));
	}

	DynamicIndex(DynamicIndex base, Collection<BeanDef> extensions) {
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
		if (id == 0 || b.typeId == 0 || schema.extensible() && id != b.typeId
				|| !schema.accepts(b.factories))
			throw new IllegalArgumentException("Invalid candidate " + b.name + " in " + schema.name());
		var beanFactory = schema.supportsBean() && b.factories instanceof HasBean bf ? bf.bean() : null;
		var dataFactory = schema.supportsData() && b.factories instanceof HasData df ? df.data() : null;
		var classEntry = new ClassEntry(id, b.typeId);
		if (byId.putIfAbsent(id, new IdEntry(b, beanFactory, dataFactory)) != null
				|| beanFactory != null && byClass.putIfAbsent(beanFactory.type(), classEntry) != null
				|| dataFactory != null && byClass.putIfAbsent(dataFactory.type(), classEntry) != null)
			throw new IllegalStateException("Duplicate candidate " + schema.name() + " typeId=" + id);
	}

	@Nullable BeanDef find(long wireId) {
		var entry = byId.get(wireId);
		return entry != null ? entry.bean : null;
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
		if (entry == null || entry.expectedTypeId != value.typeId())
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
