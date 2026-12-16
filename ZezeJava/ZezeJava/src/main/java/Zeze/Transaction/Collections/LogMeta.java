package Zeze.Transaction.Collections;

import Zeze.Transaction.LogRegistry;

/** 日志的类型身份与解码器。动态集合通过所属字段绑定，不能全局注册。 */
public sealed interface LogMeta extends LogRegistry.LogDecoder permits Meta1, Meta2 {
	int logTypeId();

	String logTypeName();

	default boolean isDynamicFieldBound() {
		return false;
	}
}
