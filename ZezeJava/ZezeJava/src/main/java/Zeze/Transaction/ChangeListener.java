package Zeze.Transaction;

/**
 * 监听 表记录 在事务提交后的变化。
 *
 * <p>同一事务对同一条记录的多次修改合并为一次通知，
 * 变更类型包括写入（Put）、删除（Remove）和编辑（Edit）。
 * 回滚的事务不会产生通知。
 *
 * <p>监听器必须在所有业务事务开始前完成注册，
 * 以保证集合增量能够完整采集。
 *
 * <p>回调在提交线程中同步执行，只能读取当前变更记录，
 * 不能访问其他表或启动新事务。
 * 需要留存的数据应在回调期间复制或编码。
 *
 * @see Changes.Record
 */
@FunctionalInterface
public interface ChangeListener {
	void OnChanged(Object key, Changes.Record r);
}
