package Zeze.Serialize;

import java.util.ArrayList;

/** 可编码对象：支持写入自身的二进制与 SQL 表示。 */
public interface Encodable {
	void encode(ByteBuffer bb);

	default int preAllocSize() {
		return 16;
	}

	/** 编码后由框架调用的尺寸反馈钩子；实现方应自行保持稳态零写入。 */
	default void preAllocSize(int size) {
	}

	default void encodeSQLStatement(ArrayList<String> parents, SQLStatement st) {
		throw new UnsupportedOperationException();
	}
}
