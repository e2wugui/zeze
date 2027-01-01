package Zeze.Metadata;

import Zeze.Metadata.Schema.DynamicDef;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Transaction.TypedSerializable;
import org.jspecify.annotations.Nullable;

/** One runtime registry per generated wrapper, shared by Bean and Data. */
public final class DynamicRegistry {
	final DynamicDef schema;

	public DynamicRegistry(DynamicDef schema) {
		this.schema = schema;
	}

	public String name() {
		return schema.name();
	}

	public boolean extensible() {
		return schema.extensible();
	}

	public long id(TypedSerializable value) {
		return schema.index().id(value);
	}

	public @Nullable Bean create(long id) {
		return schema.index().create(id);
	}

	public @Nullable Data createData(long id) {
		return schema.index().createData(id);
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
		var bean = schema.index().createBeanByClassName(className);
		if (bean != null)
			return bean;
		throw new IllegalArgumentException(schema.name() + ": unknown class " + className);
	}
}
