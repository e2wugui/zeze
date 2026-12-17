package Zeze.Transaction.Collections;

import java.lang.invoke.MethodHandle;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.DynamicBean;
import Zeze.Transaction.DynamicField;
import Zeze.Util.Reflect;
import org.jspecify.annotations.Nullable;

/** PList2 的元数据，提供受管 Bean 元素的构造工厂。 */
public final class List2Meta<V extends Bean> extends Meta1<V> {
	private static final ConcurrentHashMap<Class<? extends Bean>, List2Meta<?>> metas = new ConcurrentHashMap<>();

	final MethodHandle valueFactory;
	final @Nullable DynamicField dynamicField;

	private List2Meta(Class<V> valueClass) {
		valueFactory = Reflect.getDefaultConstructor(valueClass);
		dynamicField = null;
	}

	private List2Meta(DynamicField field) {
		Supplier<DynamicBean> factory = () -> new DynamicBean(field);
		valueFactory = Reflect.supplierMH.bindTo(factory);
		dynamicField = field;
	}

	int valueEncodeType() {
		return dynamicField != null ? IByteBuffer.DYNAMIC : IByteBuffer.BEAN;
	}

	public static List2Meta<DynamicBean> createDynamic(DynamicField field) {
		Objects.requireNonNull(field, "field");
		return new List2Meta<>(field);
	}

	public static <V extends Bean> List2Meta<V> get(Class<V> valueClass) {
		//noinspection unchecked
		return (List2Meta<V>)metas.computeIfAbsent(valueClass, vc -> {
			checkConcreteBeanValue("PList2 (LogList2)", "use createDynamic(dynamicField)", vc);
			return new List2Meta<>(vc);
		});
	}
}
