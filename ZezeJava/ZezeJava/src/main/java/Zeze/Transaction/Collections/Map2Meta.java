package Zeze.Transaction.Collections;

import java.lang.invoke.MethodHandle;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.DynamicBean;
import Zeze.Transaction.DynamicField;
import Zeze.Util.Reflect;
import org.jspecify.annotations.Nullable;

/** PMap2 及 GTable 中以受管 Bean 为值的 Map 元数据。 */
public final class Map2Meta<K, V extends Bean> extends BeanValueMapMeta<K, V> {
	private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<Class<?>, Map2Meta<?, ?>>> metas
		= new ConcurrentHashMap<>();

	public final int valueEncodeType;
	private final @Nullable Consumer<? super V> valueValidator;

	private Map2Meta(Class<K> keyClass, Class<V> valueClass) {
		this(keyClass, valueClass, Reflect.getDefaultConstructor(valueClass));
	}

	private Map2Meta(Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor) {
		this(keyClass, valueClass, Reflect.supplierMH.bindTo(valueCtor));
	}

	private Map2Meta(Class<K> keyClass, Class<V> valueClass, MethodHandle valueFactory) {
		super(keyClass, valueClass, valueFactory);
		valueEncodeType = IByteBuffer.BEAN;
		valueValidator = null;
	}

	private Map2Meta(Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor,
					 @Nullable DynamicField field, @Nullable Consumer<? super V> valueValidator) {
		super(keyClass, valueClass, Reflect.supplierMH.bindTo(valueCtor), field);
		valueEncodeType = IByteBuffer.BEAN;
		this.valueValidator = valueValidator;
	}

	private Map2Meta(Class<K> keyClass, DynamicField field) {
		super(keyClass, field);
		valueEncodeType = IByteBuffer.DYNAMIC;
		valueValidator = null;
	}

	void checkValue(V value) {
		DynamicField.checkValueOwner(dynamicField, value);
		if (valueValidator != null)
			valueValidator.accept(value);
	}

	public static <K> Map2Meta<K, DynamicBean> createDynamic(Class<K> keyClass, DynamicField field) {
		Objects.requireNonNull(field, "field");
		var keyType = Reflect.boxedClass(keyClass);
		checkNonBeanKey("LogMap2:", keyType);
		return new Map2Meta<>(keyType, field);
	}

	/** 按键和值的类型获取共享元数据，值用默认构造器创建。 */
	public static <K, V extends Bean> Map2Meta<K, V> get(Class<K> keyClass,
														 Class<V> valueClass) {
		var keyType = Reflect.boxedClass(keyClass);
		var map = metas.computeIfAbsent(keyType, kc -> {
			checkNonBeanKey("PMap2/GTable2 (LogMap2)", kc);
			return new ConcurrentHashMap<>();
		});
		var meta = map.get(valueClass);
		if (meta == null) {
			meta = map.computeIfAbsent(valueClass, ignored -> {
				Meta1.checkConcreteBeanValue("PMap2/GTable2 (LogMap2)",
					"use createDynamic(keyClass, dynamicField)", valueClass);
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
		checkNonBeanKey("PMap2/GTable2 (LogMap2)", keyType);
		Meta1.checkNotDynamicBean("PMap2/GTable2 (LogMap2)", "use createDynamic(keyClass, dynamicField)", valueClass);
		return new Map2Meta<>(keyType, valueClass, valueCtor);
	}

	/** GTable 外层行 Map 元数据，挂接前通过校验器核对行的内层 Meta。 */
	public static <K, V extends Bean> Map2Meta<K, V> createRowMeta(
			Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor,
			@Nullable DynamicField field, @Nullable Consumer<? super V> valueValidator) {
		Objects.requireNonNull(valueCtor, "valueCtor");
		var keyType = Reflect.boxedClass(keyClass);
		checkNonBeanKey("GTable outer", keyType);
		Meta1.checkNotDynamicBean("GTable outer", "use row BeanMap2 with dynamicField", valueClass);
		return new Map2Meta<>(keyType, valueClass, valueCtor, field, valueValidator);
	}
}
