package Zeze.Transaction.Collections;

import java.lang.reflect.Modifier;

import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.DynamicBean;

/** 集合 Meta 的类型准入与 Bean 编码类型规则。 */
final class MetaRules {
	private MetaRules() {
	}

	// Bean 的 equals 与 hashCode 语义不一致，会破坏键查找。须在写入缓存前拒绝。
	static void checkNonBeanKey(String family, Class<?> keyClass) {
		if (Bean.class.isAssignableFrom(keyClass))
			throw new IllegalArgumentException(
				family + " does not support Bean key type (equals-without-hashCode misbehaves in hash map), use BeanKey: "
					+ keyClass.getName());
	}

	// 不跟踪 Bean 原位修改的集合须在写入缓存前拒绝 Bean 值，原因由各家族提供。
	static void checkNonBeanValue(String family, String reason, Class<?> valueClass) {
		if (Bean.class.isAssignableFrom(valueClass))
			throw new IllegalArgumentException(
				family + " does not support Bean value type (" + reason + "): " + valueClass.getName());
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

	static int beanEncodeType(Class<? extends Bean> valueClass) {
		return DynamicBean.class.isAssignableFrom(valueClass) ? IByteBuffer.DYNAMIC : IByteBuffer.BEAN;
	}
}
