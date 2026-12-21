package Zeze.Transaction.Collections;

import java.lang.invoke.MethodHandle;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

import Zeze.Transaction.Bean;
import Zeze.Util.Reflect;
import org.jspecify.annotations.Nullable;

/** PMap2 及 GTable 中以受管 Bean 为值的 Map 元数据。 */
public final class Map2Meta<K, V extends Bean> extends BeanValueMapMeta<K, V> {
	private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<Class<?>, Map2Meta<?, ?>>> metas
		= new ConcurrentHashMap<>();

	private final @Nullable Consumer<? super V> valueValidator;

	private Map2Meta(Class<K> keyClass, Class<V> valueClass) {
		this(keyClass, valueClass, Reflect.getDefaultConstructor(valueClass), null);
	}

	private Map2Meta(Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor,
					 @Nullable Consumer<? super V> valueValidator) {
		this(keyClass, valueClass, Reflect.supplierMH.bindTo(valueCtor), valueValidator);
	}

	private Map2Meta(Class<K> keyClass, Class<V> valueClass, MethodHandle valueFactory,
					 @Nullable Consumer<? super V> valueValidator) {
		super(keyClass, valueClass, valueFactory);
		this.valueValidator = valueValidator;
	}

	void checkValue(V value) {
		if (valueValidator != null)
			valueValidator.accept(value);
	}

	/** 按键和值的类型获取共享元数据，值用默认构造器创建。 */
	public static <K, V extends Bean> Map2Meta<K, V> get(Class<K> keyClass,
														 Class<V> valueClass) {
		var keyType = Reflect.boxedClass(keyClass);
		var map = metas.computeIfAbsent(keyType, kc -> {
			checkNonBeanKey("PMap2/GTable2 (Map2Change)", kc);
			return new ConcurrentHashMap<>();
		});
		var meta = map.get(valueClass);
		if (meta == null) {
			meta = map.computeIfAbsent(valueClass, ignored -> {
				Meta1.checkConcreteBeanValue("PMap2/GTable2 (Map2Change)", valueClass);
				return new Map2Meta<>(keyType, valueClass);
			});
		}
		//noinspection unchecked
		return (Map2Meta<K, V>)meta;
	}

	/** 用自定义工厂创建独立元数据。 */
	public static <K, V extends Bean> Map2Meta<K, V> create(Class<K> keyClass,
															Class<V> valueClass,
															Supplier<V> valueCtor) {
		Objects.requireNonNull(valueCtor, "valueCtor");
		var keyType = Reflect.boxedClass(keyClass);
		checkNonBeanKey("PMap2/GTable2 (Map2Change)", keyType);
		Meta1.rejectDynamicBeanBase("PMap2/GTable2 (Map2Change)", valueClass);
		return new Map2Meta<>(keyType, valueClass, valueCtor, null);
	}

	/** GTable 外层行 Map 元数据，挂接前通过校验器核对行的内层 Meta。 */
	public static <K, V extends Bean> Map2Meta<K, V> createRowMeta(
			Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor,
			@Nullable Consumer<? super V> valueValidator) {
		Objects.requireNonNull(valueCtor, "valueCtor");
		var keyType = Reflect.boxedClass(keyClass);
		checkNonBeanKey("GTable outer", keyType);
		Meta1.rejectDynamicBeanBase("GTable outer", valueClass);
		return new Map2Meta<>(keyType, valueClass, valueCtor, valueValidator);
	}
}
