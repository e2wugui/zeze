package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;

/**
 * 供同步监听器读取、向增量流编码的最终变更。源 Bean、子节点和集合操作均可能借自事务。
 * 监听器仅可在回调期间只读访问，不能修改或留存引用。需要跨回调使用时应当场复制所需值或编码。
 */
public interface Change {
	int getVariableId();

	/** 返回字段 Tag 的类型（见 {@link Zeze.Serialize.IByteBuffer}）。 */
	int wireType();

	/** 写出载荷，字段 Tag 由父节点写入。 */
	void encode(ByteBuffer bb);
}
