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

	public static Schema.Builder demoSchemas() {
		return Schema.builder()
				.modules(demo.App.moduleClasses())
				.include(Zeze.Component.SafeBatch.SCHEMA)
				.extend(Zeze.Builtin.Collections.Queue.QueueValue.REGISTRY, demo.Bean1.SCHEMA)
				.extend(Zeze.Builtin.Timer.TimerCustomData.REGISTRY, Zeze.Component.TestBean.SCHEMA)
				.extend(Zeze.Builtin.Timer.OnlineTimerData.REGISTRY, Zeze.Component.TestBean.SCHEMA)
				.extend(Zeze.Builtin.Collections.Queue.QueueValue.REGISTRY, BMyBean.SCHEMA)
				.extend(Zeze.Builtin.Collections.LinkedMap.LinkedMapValue.REGISTRY, BMyBean.SCHEMA)
				.extend(Zeze.Builtin.Collections.DepartmentTree.DepartmentValue.REGISTRY, BMyBean.SCHEMA);
	}
}
