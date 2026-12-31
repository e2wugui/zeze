package Zeze.Metadata;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 内置字段类型名、兼容性分组、SQL 类型族与向量维度的单一数据源。 */
enum BuiltinType {
	BOOL("bool", CompatGroup.NUMBER, SqlFamily.BOOL, 1, 0),
	BYTE("byte", CompatGroup.NUMBER, SqlFamily.NUMBER, 1, 0),
	SHORT("short", CompatGroup.NUMBER, SqlFamily.NUMBER, 2, 0),
	INT("int", CompatGroup.NUMBER, SqlFamily.NUMBER, 3, 0),
	LONG("long", CompatGroup.NUMBER, SqlFamily.NUMBER, 4, 0),
	FLOAT("float", CompatGroup.NUMBER, SqlFamily.NUMBER, 5, 0),
	DOUBLE("double", CompatGroup.NUMBER, SqlFamily.NUMBER, 6, 0),
	STRING("string", CompatGroup.BYTES, SqlFamily.BYTES, 1, 0),
	BINARY("binary", CompatGroup.BYTES, SqlFamily.BYTES, 2, 0),
	DECIMAL("decimal", CompatGroup.BYTES, SqlFamily.DECIMAL, 1, 0),
	VECTOR2("vector2", CompatGroup.VECTOR, SqlFamily.FLOAT_VECTOR, 1, 2),
	VECTOR2INT("vector2int", CompatGroup.VECTOR, SqlFamily.INT_VECTOR, 1, 2),
	VECTOR3("vector3", CompatGroup.VECTOR, SqlFamily.FLOAT_VECTOR, 1, 3),
	VECTOR3INT("vector3int", CompatGroup.VECTOR, SqlFamily.INT_VECTOR, 1, 3),
	VECTOR4("vector4", CompatGroup.VECTOR, SqlFamily.FLOAT_VECTOR, 1, 4),
	QUATERNION("quaternion", CompatGroup.VECTOR, SqlFamily.FLOAT_VECTOR, 1, 4),
	LIST("list", CompatGroup.LIST, SqlFamily.JSON, 1, 0),
	ARRAY("array", CompatGroup.LIST, SqlFamily.JSON, 1, 0),
	SET("set", CompatGroup.SET, SqlFamily.JSON, 1, 0),
	MAP("map", CompatGroup.MAP, SqlFamily.JSON, 1, 0),
	SORTED_MAP("sortedmap", CompatGroup.MAP, SqlFamily.JSON, 1, 0),
	GTABLE("gtable", CompatGroup.GTABLE, SqlFamily.GRID, 1, 0),
	DYNAMIC("dynamic", CompatGroup.DYNAMIC, SqlFamily.JSON, 1, 0);

	enum CompatGroup {
		NUMBER, BYTES, LIST, SET, MAP, VECTOR, GTABLE, DYNAMIC
	}

	enum SqlFamily {
		BOOL, NUMBER, BYTES, INT_VECTOR, FLOAT_VECTOR, JSON, GRID, DECIMAL
	}

	final String wireName;
	final CompatGroup compatGroup;
	final SqlFamily sqlFamily;
	final int sqlRank;
	final int vectorDimensions;

	BuiltinType(String wireName, CompatGroup compatGroup, SqlFamily sqlFamily, int sqlRank, int vectorDimensions) {
		this.wireName = wireName;
		this.compatGroup = compatGroup;
		this.sqlFamily = sqlFamily;
		this.sqlRank = sqlRank;
		this.vectorDimensions = vectorDimensions;
	}

	private static final Map<String, BuiltinType> BY_NAME;

	static {
		var map = new HashMap<String, BuiltinType>(values().length * 2);
		for (var type : values())
			map.put(type.wireName, type);
		map.put("boolean", BOOL); // 兼容历史 V4 快照中的别名
		BY_NAME = Map.copyOf(map);
	}

	static @Nullable BuiltinType find(String typeName) {
		return BY_NAME.get(typeName);
	}

	static BuiltinType require(String typeName) {
		var type = find(typeName);
		if (type == null)
			throw new UnsupportedOperationException("unknown type=" + typeName);
		return type;
	}
}
