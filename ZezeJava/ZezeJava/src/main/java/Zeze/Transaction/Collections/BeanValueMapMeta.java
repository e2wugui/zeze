package Zeze.Transaction.Collections;

import java.lang.invoke.MethodHandle;

import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.DynamicBean;
import Zeze.Util.Task;

/** {@link Map2Meta} 和 {@link SortedMap2Meta} 共用的 Bean 值元数据。 */
sealed abstract class BeanValueMapMeta<K, V extends Bean> extends Meta2<K, V> permits Map2Meta, SortedMap2Meta {
	public final int valueEncodeType;
	final MethodHandle valueFactory;

	BeanValueMapMeta(Class<K> keyClass, Class<V> valueClass, MethodHandle valueFactory) {
		super(keyClass, valueClass);
		valueEncodeType = DynamicBean.class.isAssignableFrom(valueClass) ? IByteBuffer.DYNAMIC : IByteBuffer.BEAN;
		this.valueFactory = valueFactory;
	}

	V createValue() {
		try {
			//noinspection unchecked
			return (V)valueFactory.invoke();
		} catch (Throwable e) {
			throw Task.forceThrow(e);
		}
	}
}
