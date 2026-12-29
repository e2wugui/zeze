package Zeze.Collections;

import java.util.function.Supplier;
import Zeze.Transaction.Bean;
import Zeze.Util.Reflect;
import Zeze.Util.Task;

/** Resolve the caller-supplied container value class once, independently of wire decoding. */
final class BeanConstructor {
	private BeanConstructor() {
	}

	static <T extends Bean> Supplier<T> of(Class<T> type) {
		var ctor = Reflect.getDefaultConstructor(type);
		return () -> {
			try {
				return type.cast(ctor.invoke());
			} catch (Throwable e) {
				throw Task.forceThrow(e);
			}
		};
	}
}
