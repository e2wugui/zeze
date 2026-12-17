package Zeze.Transaction;

import java.sql.SQLException;

/** 数据库点查命中时同步调用一次。 */
@FunctionalInterface
public interface TableFindHandle {
	/**
	 * KV 表传入 ByteBuffer，关系表传入已定位到当前行的 ResultSet。
	 * 结果集只在回调期间有效，不得移动、关闭或保存到回调之外。
	 */
	void handle(Object value) throws SQLException;
}
