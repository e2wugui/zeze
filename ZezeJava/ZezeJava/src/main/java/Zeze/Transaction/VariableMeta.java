package Zeze.Transaction;

/** Bean / BeanKey 字段结构元信息。 */
public record VariableMeta(int id, String name, String type, String key, String value) {

	// 推导 type/key/value 字段的 schema 类型名，命名与生成器的 Variable.GetTypeFullName 一致。
	public static String schemaTypeName(Class<?> cls) {
		if (cls == Boolean.class || cls == boolean.class)
			return "bool";
		if (cls == Byte.class || cls == byte.class)
			return "byte";
		if (cls == Short.class || cls == short.class)
			return "short";
		if (cls == Integer.class || cls == int.class)
			return "int";
		if (cls == Long.class || cls == long.class)
			return "long";
		if (cls == Float.class || cls == float.class)
			return "float";
		if (cls == Double.class || cls == double.class)
			return "double";
		if (cls == String.class)
			return "string";
		if (cls == Zeze.Net.Binary.class)
			return "binary";
		if (cls == java.math.BigDecimal.class)
			return "decimal";
		if (DynamicBean.class.isAssignableFrom(cls))
			return "dynamic";
		if (cls == Zeze.Serialize.Vector2.class)
			return "vector2";
		if (cls == Zeze.Serialize.Vector2Int.class)
			return "vector2int";
		if (cls == Zeze.Serialize.Vector3.class)
			return "vector3";
		if (cls == Zeze.Serialize.Vector3Int.class)
			return "vector3int";
		if (cls == Zeze.Serialize.Vector4.class)
			return "vector4";
		if (cls == Zeze.Serialize.Quaternion.class)
			return "quaternion";
		return cls.getName();
	}
}
