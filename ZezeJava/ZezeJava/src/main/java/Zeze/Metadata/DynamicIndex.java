package Zeze.Metadata;

import java.util.IdentityHashMap;
import java.util.List;
import Zeze.Metadata.Schema.BeanDef;
import Zeze.Metadata.Schema.DynamicDef;
import Zeze.Metadata.Schema.HasBean;
import Zeze.Metadata.Schema.HasData;
import Zeze.Transaction.TypedSerializable;
import Zeze.Util.LongHashMap;
import org.jspecify.annotations.Nullable;

/** 构造完成后只读。每批扩展在原索引的副本上校验，成功后由注册表发布。 */
final class DynamicIndex {
	private record Entry(long wireId, BeanDef bean) {
	}

	private final DynamicDef schema;
	private final LongHashMap<BeanDef> byId;
	private final IdentityHashMap<Class<?>, Entry> byClass;

	DynamicIndex(DynamicDef schema) {
		this.schema = schema;
		byId = new LongHashMap<>();
		byClass = new IdentityHashMap<>();
		for (var c : schema.candidates())
			add(c.wireId(), Schema.requireStatic(c.target(), "SCHEMA", BeanDef.class));
	}

	DynamicIndex(DynamicIndex base, List<BeanDef> extensions) {
		schema = base.schema;
		byId = new LongHashMap<>(base.byId);
		byClass = new IdentityHashMap<>(base.byClass);
		for (var bean : extensions) {
			if (byId.get(bean.typeId) != bean)
				add(bean.typeId, bean);
		}
	}

	private void add(long id, BeanDef b) {
		if (id == 0 || b.typeId == 0 || schema.extensible() && id != b.typeId
				|| !schema.accepts(b.factories))
			throw new IllegalArgumentException("Invalid candidate " + b.name + " in " + schema.name());
		var entry = new Entry(id, b);
		if (byId.putIfAbsent(id, b) != null
				|| b.factories instanceof HasBean bf && byClass.putIfAbsent(bf.bean().type(), entry) != null
				|| b.factories instanceof HasData df && byClass.putIfAbsent(df.data().type(), entry) != null)
			throw new IllegalStateException("Duplicate candidate " + schema.name() + " typeId=" + id);
	}

	@Nullable BeanDef find(long wireId) {
		return byId.get(wireId);
	}

	long id(TypedSerializable value) {
		var entry = byClass.get(value.getClass());
		if (entry == null || entry.bean.typeId != value.typeId())
			throw new IllegalArgumentException("Undeclared " + value.getClass().getName() + " in " + schema.name());
		return entry.wireId;
	}

	@Nullable BeanDef findBeanByClassName(String className) {
		for (var it = byId.iterator(); it.moveToNext(); ) {
			var b = it.value();
			if (b.factories instanceof HasBean f && f.bean().type().getName().equals(className))
				return b;
		}
		return null;
	}

	void forEach(LongHashMap.LongObjectConsumer<BeanDef> visitor) {
		byId.foreach(visitor);
	}
}
