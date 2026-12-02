package Zeze.Transaction;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 关系映射数据库接口：打开关系表并提供类型映射与 string key 列类型。 */
public interface DatabaseRelationalMapping {
	Database.Table openRelationalTable(String name);
	Map<String, String> getSqlTypeMap();

	/** 普通 decimal 值的无损 SQL 类型，供键和值共用映射缺少此类型时使用。 */
	default @Nullable String getDecimalValueSqlType() {
		return null;
	}

	// 提供默认值，一般关系数据库都有这个。
	default String getKeyStringType() {
		return "VARCHAR(256)";
	}
}
