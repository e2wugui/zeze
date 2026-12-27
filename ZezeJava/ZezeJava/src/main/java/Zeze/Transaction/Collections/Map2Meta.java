package Zeze.Transaction.Collections;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import Zeze.Util.Reflect;
import org.jspecify.annotations.Nullable;

/** PMap2 及 GTable 中以受管 Bean 为值的 Map 元数据。 */
public final class Map2Meta<K, V extends MapValueBean> extends BeanValueMapMeta<K, V> {
	private static final String FAMILY = "PMap2/GTable2 (Map2Change)";
	private static final MapMetaCache<Map2Meta<?, ?>> metas
			= new MapMetaCache<>(FAMILY, false, Map2Meta::newChecked);

	private final @Nullable Consumer<? super V> valueValidator;

	private Map2Meta(Class<K> keyClass, Class<V> valueClass) {
		this(keyClass, valueClass, Meta1.defaultValueFactory(valueClass), null);
	}

	private Map2Meta(Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor,
					 @Nullable Consumer<? super V> valueValidator) {
		super(keyClass, valueClass, valueCtor);
		this.valueValidator = valueValidator;
	}

	private static <K, V extends MapValueBean> Map2Meta<K, V> newChecked(Class<?> keyType, Class<?> valueType) {
		MetaRules.checkConcreteBeanValue(FAMILY, valueType);
		//noinspection unchecked
		return new Map2Meta<>((Class<K>)keyType, (Class<V>)valueType);
	}

	boolean hasValueValidator() {
		return valueValidator != null;
	}

	void checkValue(V value) {
		if (valueValidator != null)
			valueValidator.accept(value);
	}

	/** 按键和值的类型获取共享元数据，值用默认构造器创建。 */
	public static <K, V extends MapValueBean> Map2Meta<K, V> get(Class<K> keyClass,
														 Class<V> valueClass) {
		//noinspection unchecked
		return (Map2Meta<K, V>)metas.get(keyClass, valueClass);
	}

	/** 用自定义工厂创建独立元数据。 */
	public static <K, V extends MapValueBean> Map2Meta<K, V> create(Class<K> keyClass,
															Class<V> valueClass,
															Supplier<V> valueCtor) {
		Objects.requireNonNull(valueCtor, "valueCtor");
		var keyType = Reflect.boxedClass(keyClass);
		MetaRules.checkNonBeanKey(FAMILY, keyType);
		MetaRules.rejectDynamicBeanBase(FAMILY, valueClass);
		return new Map2Meta<>(keyType, valueClass, valueCtor, null);
	}

	/** GTable 外层行 Map 元数据，挂接前通过校验器核对行的内层 Meta。 */
	public static <K, V extends MapValueBean> Map2Meta<K, V> createRowMeta(
			Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor,
			@Nullable Consumer<? super V> valueValidator) {
		Objects.requireNonNull(valueCtor, "valueCtor");
		var keyType = Reflect.boxedClass(keyClass);
		MetaRules.checkNonBeanKey("GTable outer", keyType);
		MetaRules.rejectDynamicBeanBase("GTable outer", valueClass);
		return new Map2Meta<>(keyType, valueClass, valueCtor, valueValidator);
	}
}
