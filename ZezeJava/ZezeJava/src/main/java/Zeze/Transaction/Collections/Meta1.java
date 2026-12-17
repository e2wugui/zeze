package Zeze.Transaction.Collections;

import java.lang.reflect.Modifier;

import Zeze.Transaction.Bean;
import Zeze.Transaction.DynamicBean;
import Zeze.Util.Reflect;

/**
 * 单值类型日志的公共元数据。各家族定义自己的线上类型号。
 * <ul>
 *   <li>{@link List1Meta} 和 {@link Set1Meta} 提供非 Bean 元素的编解码。</li>
 *   <li>{@link List2Meta} 提供受管 Bean 元素的工厂，动态元素按字段绑定。</li>
 *   <li>{@link LogOneMeta} 和 {@link BeanKeyMeta} 分别提供单个 Bean 和 BeanKey 的解码工厂。</li>
 * </ul>
 */
public sealed abstract class Meta1<V> implements LogMeta permits BeanKeyMeta, List1Meta, List2Meta, LogOneMeta, Set1Meta {
	public final int logTypeId;
	public final String name;

	Meta1(int logTypeId, String name) {
		this.logTypeId = logTypeId;
		this.name = name;
	}

	@Override
	public final int logTypeId() {
		return logTypeId;
	}

	@Override
	public final String logTypeName() {
		return name;
	}

	// hashLog 将基本类型和装箱类型视为同一类型，注册时比较的名称也必须一致。
	static String boxedName(Class<?> type) {
		return Reflect.boxedClass(type).getName();
	}

	// 写入缓存前拒绝 Bean 值，拒绝原因由各家族提供。
	static void checkNonBeanValue(String family, String reason, Class<?> valueClass) {
		if (Bean.class.isAssignableFrom(valueClass))
			throw new IllegalArgumentException(
				family + " does not support Bean value type " + reason + ": " + valueClass.getName());
	}

	// 动态集合必须绑定所属 DynamicField，禁止走无字段的常规构造或全局工厂。
	static void checkNotDynamicBean(String family, String advice, Class<?> valueClass) {
		if (valueClass == DynamicBean.class)
			throw new IllegalArgumentException(
				family + " does not support DynamicBean value, " + advice + ": " + valueClass.getName());
	}

	// 默认构造器工厂须接收具体非 DynamicBean 类，避免落入反射偷抛受检异常或缓存不可实例化的解码器。
	static void checkConcreteBeanValue(String family, String dynamicAdvice, Class<?> valueClass) {
		checkNotDynamicBean(family, dynamicAdvice, valueClass);
		if (Modifier.isAbstract(valueClass.getModifiers()))
			throw new IllegalArgumentException(
				family + " requires a concrete Bean class: " + valueClass.getName());
	}
}
