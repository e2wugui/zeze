package Zeze.Transaction;

import java.util.Objects;
import java.util.function.LongFunction;
import java.util.function.ToLongFunction;

import org.jspecify.annotations.Nullable;

/** 动态字段的类型映射描述符：在字段声明处复用，约束动态容器归属与跨字段复制。 */
public final class DynamicField {
	final int fieldId;
	final ToLongFunction<? super Bean> get;
	final LongFunction<@Nullable Bean> create;

	private DynamicField(int fieldId, ToLongFunction<? super Bean> get, LongFunction<@Nullable Bean> create) {
		this.fieldId = fieldId;
		this.get = get;
		this.create = create;
	}

	/** 声明动态字段的编号与类型映射。 */
	public static DynamicField declare(int fieldId,
									   ToLongFunction<? super Bean> get,
									   LongFunction<@Nullable Bean> create) {
		Objects.requireNonNull(get, "get");
		Objects.requireNonNull(create, "create");
		if (fieldId <= 0 || fieldId > Bean.MAX_VARIABLE_ID)
			throw new IllegalArgumentException("invalid dynamic fieldId=" + fieldId);
		return new DynamicField(fieldId, get, create);
	}

	/** 直接插入时，包装器须由目标字段创建。 */
	public static void checkValueOwner(@Nullable DynamicField field, Bean value) {
		if (field != null && value instanceof DynamicBean dynamic && dynamic.dynamicField() != field)
			throw new IllegalArgumentException("dynamic value was not created for field " + field.fieldId);
	}

	/** 同字段复制保留原编号。跨字段复制使用目标字段的映射。 */
	@SuppressWarnings("unchecked")
	public static <V extends Bean> V copyValue(@Nullable DynamicField target, V value) {
		if (target == null || !(value instanceof DynamicBean dynamic) || dynamic.dynamicField() == target)
			return (V)value.copy();
		var copy = new DynamicBean(target);
		if (!dynamic.isEmpty())
			copy.assign(dynamic);
		return (V)copy;
	}
}
