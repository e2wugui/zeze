package Zeze.Transaction;

import java.sql.ResultSet;
import org.jspecify.annotations.Nullable;

/** 数据库逐行回调。后端只调用与表类型对应的方法，返回 false 时停止扫描。 */
public interface TableWalkDatabaseHandle {
	/** 仅扫描键时 value 为 null。 */
	boolean handleKV(byte[] key, byte @Nullable [] value) throws Exception;

	/** rs 已定位到当前行，只在本次回调内有效，不能移动或关闭游标。 */
	boolean handleRelationRS(ResultSet rs) throws Exception;
}
