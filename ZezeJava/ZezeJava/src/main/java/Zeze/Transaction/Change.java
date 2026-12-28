package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;

/**
 * 描述一次事务提交对数据产生的最终修改。
 *
 * <p>例如，同一个整数在事务中从 1 改为 2，又改为 3，
 * 最终变更只需记录新值 3。集合则可以通过增量操作描述变化。
 *
 * <p>变更可供监听器读取，也可编码后传输，
 * 用于在已有数据上复现本次修改。
 *
 * <p>变更对象可能引用事务中的数据，监听器只能在回调期间
 * 只读访问，需要留存时应复制所需数据或编码。
 *
 * @see BeanChange
 * @see TransactionLog
 */
public interface Change {
	int getVariableId();

	/** 返回字段 Tag 的类型（见 {@link Zeze.Serialize.IByteBuffer}）。 */
	int wireType();

	/** 写出载荷，字段 Tag 由父节点写入。 */
	void encode(ByteBuffer bb);
}
