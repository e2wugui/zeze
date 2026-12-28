package Zeze.Transaction;

import org.jspecify.annotations.Nullable;

/**
 * 事务日志，保存当前事务可见、尚未写回受管对象的修改。
 *
 * <p>以受管 Bean 的普通字段为例，写入时将新值存入日志，
 * 读取时优先取日志中的值，没有对应日志时才读取字段原值。
 * 同一字段多次写入，当前保存点只保留最后一次写入的值。
 *
 * <p>嵌套事务提交时将修改合并到父保存点，回滚时丢弃本层修改。
 * 只有最外层事务提交时，才调用 {@link #commit()} 将修改写回受管对象。
 *
 * @see Savepoint
 * @see Change
 */
public interface TransactionLog {
	@Nullable Bean getBelong();

	int getVariableId();

	default long getLogKey() {
		var owner = getBelong();
		if (owner == null)
			throw new IllegalStateException("decoded log has no transaction target");
		return owner.objectId() + getVariableId();
	}

	default TransactionLog beginSavepoint() {
		return this;
	}

	default void endSavepoint(Savepoint parent) {
		parent.putLog(this);
	}

	void commit();
}
