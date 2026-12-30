package Zeze;

import Zeze.Metadata.Schema;
import java.util.function.Supplier;
import Zeze.Transaction.Bean;

/** Hand-written fixtures use the same class-based declarations as generated modules. */
public final class DynamicFixtures {
	private DynamicFixtures() {
	}

	public static <T extends Bean> Schema.BeanDef bean(Class<T> type, Supplier<T> factory) {
		return Schema.bean(type, factory.get().typeId(), factory).build();
	}

	public static void collections(Application app) {
		app.registerExtensions(Schema.module()
				.extend(Zeze.Builtin.Collections.Queue.QueueValue.REGISTRY, BMyBean.SCHEMA)
				.extend(Zeze.Builtin.Collections.LinkedMap.LinkedMapValue.REGISTRY, BMyBean.SCHEMA)
				.extend(Zeze.Builtin.Collections.DepartmentTree.DepartmentValue.REGISTRY, BMyBean.SCHEMA)
				.build().extensions());
	}
}
