package Zeze.Transaction.Collections;

import java.lang.reflect.Modifier;

import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.DynamicBean;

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

	// 写入缓存前拒绝 Bean 值，拒绝原因由各家族提供。
	static void checkNonBeanValue(String family, String reason, Class<?> valueClass) {
		if (Bean.class.isAssignableFrom(valueClass))
			throw new IllegalArgumentException(
				family + " does not support Bean value type " + reason + ": " + valueClass.getName());
	}

	static int beanEncodeType(Class<? extends Bean> valueClass) {
		return DynamicBean.class.isAssignableFrom(valueClass) ? IByteBuffer.DYNAMIC : IByteBuffer.BEAN;
	}

	// 动态集合必须使用具体的 DynamicBean 子类，禁止传抽象基类 DynamicBean.class。
	static void rejectDynamicBeanBase(String family, Class<?> valueClass) {
		if (valueClass == DynamicBean.class)
			throw new IllegalArgumentException(
				family + " requires a concrete DynamicBean subclass: " + valueClass.getName());
	}

	// 默认构造器工厂须接收具体类，避免落入反射偷抛受检异常或缓存不可实例化的构造器。
	static void checkConcreteBeanValue(String family, Class<?> valueClass) {
		rejectDynamicBeanBase(family, valueClass);
		if (Modifier.isAbstract(valueClass.getModifiers()))
			throw new IllegalArgumentException(
				family + " requires a concrete Bean class: " + valueClass.getName());
	}
}
