package Zeze.Metadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.stream.Collectors;
import Zeze.Metadata.Schemas.Column;
import Zeze.Metadata.Schemas.ColumnComparator;
import Zeze.Metadata.Schemas.Variable;
import Zeze.Transaction.DatabaseRelationalMapping;
import Zeze.Util.KVNotNull;

/** SQL 列按字段 ID 路径匹配，名称仅用于物理列。 */
final class RelationalSchema {
	private final Schemas schemas;
	private final ArrayList<Column> columns;
	private final DatabaseRelationalMapping mapping;
	private final HashSet<String> ancestors = new HashSet<>();

	private RelationalSchema(Schemas schemas, ArrayList<Column> columns, DatabaseRelationalMapping mapping) {
		this.schemas = schemas;
		this.columns = columns;
		this.mapping = mapping;
	}

	static String build(Schemas schemas, Schemas.Table table, ArrayList<Column> columns,
						DatabaseRelationalMapping mapping) {
		var builder = new RelationalSchema(schemas, columns, mapping);
		var key = new Variable();
		key.id = 1;
		key.name = "__key";
		key.typeName = table.keyName;
		builder.expand(key, key.name, new int[]{1}, true);
		columns.sort(new ColumnComparator());
		var keyColumns = columns.stream().map(c -> c.name).collect(Collectors.joining(","));
		var value = new Variable();
		value.id = 2;
		value.typeName = table.valueName;
		builder.expand(value, "", new int[]{2}, false);
		columns.sort(new ColumnComparator());
		var names = new HashMap<String, Column>();
		for (var column : columns) {
			var other = names.putIfAbsent(column.name, column);
			if (other != null)
				throw new IllegalStateException("duplicate column name '" + column.name + "': varIds "
						+ Arrays.toString(other.varIds) + " vs " + Arrays.toString(column.varIds));
		}
		return keyColumns;
	}

	private static int[] append(int[] path, int id) {
		var result = Arrays.copyOf(path, path.length + 1);
		result[path.length] = id;
		return result;
	}

	private void expand(Variable variable, String name, int[] path, boolean key) {
		var type = variable.typeName;
		var bean = schemas.beans.get(type);
		if (bean != null) {
			if (!ancestors.add(type))
				throw new IllegalStateException("Recursive relational field " + name);
			for (var field : bean.getVariables().values())
				expand(field, name.isEmpty() ? field.name : name + "_" + field.name, append(path, field.id), key);
			ancestors.remove(type);
			return;
		}
		var sql = mapping.getSqlTypeMap().get(type);
		if (sql == null && !key && type.equals("decimal"))
			sql = mapping.getDecimalValueSqlType();
		if (sql == null)
			throw new UnsupportedOperationException("unknown sql type=" + type);
		if (key && type.equals("string"))
			sql = mapping.getKeyStringType();
		int dimensions = switch (type) {
			case "vector2", "vector2int" -> 2;
			case "vector3", "vector3int" -> 3;
			case "vector4", "quaternion" -> 4;
			default -> 0;
		};
		if (dimensions == 0)
			columns.add(new Column(name, path, variable, sql));
		for (int i = 0; i < dimensions; i++)
			columns.add(new Column(name + "_" + "xyzw".charAt(i), append(path, i + 1), variable, sql));
	}

	private static KVNotNull<Integer, Integer> catType(String type) {
		return switch (type) {
			//@formatter:off
		case "bool","byte"->KVNotNull.create(0, 1); // bool<->byte
		case "short"->KVNotNull.create(0, 2); // byte->short->int->long->float->double
		case "int"->KVNotNull.create(0, 3);case "long"->KVNotNull.create(0, 4);case "float"->KVNotNull.create(0, 5);case "double"->KVNotNull.create(0, 6);case "string"->KVNotNull.create(1, 1); // string->binary
		case "binary"->KVNotNull.create(1, 2);case "vector2int","vector3int"->KVNotNull.create(2, 1); // 允许互转

		case "vector2","vector3","vector4","quaternion"->KVNotNull.create(3, 1); // 允许自由互转，返回同一个值即可。

		case "dynamic","list","array","set","map","sortedmap"->KVNotNull.create(4, 1); // 这几个类型不是都能互转的。他们的兼容性遵循ByteBuffer的要求，关系映射这里不做检查。
		case "gtable"->KVNotNull.create(5, 1); // 这几个类型不是都能互转的。他们的兼容性遵循ByteBuffer的要求，关系映射这里不做检查。
		case "decimal"->KVNotNull.create(6, 1); // 文本存储，逻辑类型只与 decimal 兼容。
		//@formatter:on
			default -> throw new UnsupportedOperationException("unknown type=" + type);
		};
	}

	// 检查兼容，并返回列是否需要change。
	private static boolean checkCompatibleAndChange(Column a, Column b) {
		var aType = catType(a.variableTypeName);
		var bType = catType(b.variableTypeName);
		if (!Objects.equals(aType.getKey(), bType.getKey()))
			throw new IllegalStateException("type change not compatible, cat!");
		if (aType.getValue() < bType.getValue())
			throw new IllegalStateException("type change not compatible, type!");

		// change detect
		if (!a.name.equals(b.name))
			return true;
		return !aType.getValue().equals(bType.getValue());
	}

	static void diff(Schemas.RelationalTable table) {
		var current = table.current;
		var previous = table.previous;
		var add = table.add;
		var change = table.change;
		var remove = table.remove;
		var comparator = new ColumnComparator();
		var itCur = current.iterator();
		var itPre = previous.iterator();
		if (itCur.hasNext() && itPre.hasNext()) {
			var eCur = itCur.next();
			var ePre = itPre.next();
			while (true) {
				var c = comparator.compare(eCur, ePre);
				if (c == 0) {
					if (checkCompatibleAndChange(eCur, ePre)) {
						eCur.change = ePre;
						change.add(eCur);
					}

					// fetch both
					if (itCur.hasNext() && itPre.hasNext()) {
						eCur = itCur.next();
						ePre = itPre.next();
						continue;
					}
					break;
				}
				if (c < 0) {
					add.add(eCur);
					if (!itCur.hasNext()) {
						remove.add(ePre);
						break;
					}
					eCur = itCur.next();
					continue;
				}
				remove.add(ePre);
				if (!itPre.hasNext()) {
					add.add(eCur);
					break;
				}
				ePre = itPre.next();
			}
		}
		while (itCur.hasNext()) {
			var eCur = itCur.next();
			add.add(eCur);
		}
		while (itPre.hasNext()) {
			var ePre = itPre.next();
			remove.add(ePre);
		}
	}
}
