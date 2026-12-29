package Zeze;

import java.util.List;
import java.util.function.Supplier;
import Zeze.Schema.BeanDef;
import Zeze.Schema.DynamicDef;
import Zeze.Schema.ExtensionDef;
import Zeze.Transaction.Bean;

/** Application-local declarations for hand-written test codecs. */
public final class DynamicFixtures {
	private DynamicFixtures() {
	}

	private static final java.util.Map<Class<?>, BeanDef> types = new java.util.concurrent.ConcurrentHashMap<>();

	@SuppressWarnings("unchecked")
	public static <T extends Bean> ExtensionDef extension(DynamicDef target, Supplier<T> factory) {
		var value = factory.get();
		var type = (Class<T>)value.getClass();
		return Schema.extend(target, types.computeIfAbsent(type,
				key -> Schema.bean(type, value.typeId(), factory).build()));
	}

	public static void collections(Application app) {
		app.registerExtensions(List.of(
				extension(Zeze.Builtin.Collections.Queue.QueueValue.SCHEMA, BMyBean::new),
				extension(Zeze.Builtin.Collections.LinkedMap.LinkedMapValue.SCHEMA, BMyBean::new),
				extension(Zeze.Builtin.Collections.DepartmentTree.DepartmentValue.SCHEMA, BMyBean::new)));
	}
}
