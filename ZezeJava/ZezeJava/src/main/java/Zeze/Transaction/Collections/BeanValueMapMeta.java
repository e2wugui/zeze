package Zeze.Transaction.Collections;

import java.lang.invoke.MethodHandle;
import java.util.function.Supplier;

import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Util.Task;
import Zeze.Transaction.DynamicBean;
import Zeze.Transaction.DynamicField;
import Zeze.Util.Reflect;
import org.jspecify.annotations.Nullable;

/** {@link Map2Meta} 和 {@link SortedMap2Meta} 共用的 Bean 值元数据。 */
sealed abstract class BeanValueMapMeta<K, V extends Bean> extends Meta2<K, V> permits Map2Meta, SortedMap2Meta {
	public final int valueEncodeType;
	final MethodHandle valueFactory;
	final @Nullable DynamicField dynamicField;

	BeanValueMapMeta(Class<K> keyClass, Class<V> valueClass, MethodHandle valueFactory) {
		this(keyClass, valueClass, valueFactory, null);
	}

	BeanValueMapMeta(Class<K> keyClass, DynamicField field) {
		this(keyClass, DynamicBean.class, dynamicFactory(field), field);
	}

	BeanValueMapMeta(Class<K> keyClass, Class<?> valueClass, MethodHandle valueFactory,
					 @Nullable DynamicField field) {
		super(keyClass, valueClass);
		// 动态 GTable 的外层也携带 dynamicField，但行本身仍是 BEAN。
		valueEncodeType = valueClass == DynamicBean.class ? IByteBuffer.DYNAMIC : IByteBuffer.BEAN;
		this.valueFactory = valueFactory;
		dynamicField = field;
	}

	V createValue() {
		try {
			//noinspection unchecked
			return (V)valueFactory.invoke();
		} catch (Throwable e) {
			throw Task.forceThrow(e);
		}
	}

	private static MethodHandle dynamicFactory(DynamicField field) {
		Supplier<DynamicBean> factory = () -> new DynamicBean(field);
		return Reflect.supplierMH.bindTo(factory);
	}
}
