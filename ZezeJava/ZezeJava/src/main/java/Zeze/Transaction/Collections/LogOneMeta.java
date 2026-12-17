package Zeze.Transaction.Collections;

import java.lang.invoke.MethodHandle;
import java.util.concurrent.ConcurrentHashMap;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Util.Reflect;

/** CollOne 的单 Bean 日志元数据。 */
public final class LogOneMeta<V extends Bean> extends Meta1<V> {
	// 线上日志类型号的哈希前缀，须保持原样。
	private static final long headHash = Bean.hash64("Zeze.Transaction.Collections.LogOne<");
	private static final ConcurrentHashMap<Class<? extends Bean>, LogOneMeta<?>> metas = new ConcurrentHashMap<>();

	final MethodHandle valueFactory;

	private LogOneMeta(Class<V> valueClass) {
		super(Bean.hashLog(headHash, valueClass), "LogOne:" + valueClass.getName());
		valueFactory = Reflect.getDefaultConstructor(valueClass);
	}

	public static <V extends Bean> LogOneMeta<V> get(Class<V> beanClass) {
		//noinspection unchecked
		return (LogOneMeta<V>)metas.computeIfAbsent(beanClass, bc -> {
			checkConcreteBeanValue("CollOne (LogOne)", "use a DynamicBean field directly", bc);
			return new LogOneMeta<>(bc);
		});
	}

	@Override
	public LogOneValue<V> decode(int variableId, IByteBuffer input) {
		return LogOneValue.decode(variableId, this, input);
	}
}
