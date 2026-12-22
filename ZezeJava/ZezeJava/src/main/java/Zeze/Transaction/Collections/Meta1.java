package Zeze.Transaction.Collections;

import java.lang.invoke.MethodHandle;
import java.util.function.Supplier;

import Zeze.Util.Reflect;
import Zeze.Util.Task;

/**
 * 单值集合的公共元数据。
 * <ul>
 *   <li>{@link List1Meta} 和 {@link Set1Meta} 提供非 Bean 元素的编解码。</li>
 *   <li>{@link List2Meta} 提供受管 Bean 元素的构造工厂。</li>
 * </ul>
 */
public sealed abstract class Meta1<V> permits List1Meta, List2Meta, Set1Meta {
	Meta1() {
	}

	// 默认构造器句柄只在创建工厂时包装一次，之后按 Supplier 调用。
	static <T> Supplier<T> defaultValueFactory(Class<T> valueClass) {
		MethodHandle ctor = Reflect.getDefaultConstructor(valueClass);
		return () -> {
			try {
				//noinspection unchecked
				return (T)ctor.invoke();
			} catch (Throwable e) {
				throw Task.forceThrow(e);
			}
		};
	}
}
