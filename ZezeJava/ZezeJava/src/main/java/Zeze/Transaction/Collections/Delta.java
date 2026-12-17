package Zeze.Transaction.Collections;

import Zeze.Serialize.IByteBuffer;

/** 固定操作字段共用的读取检查。未知业务字段由外层 Bean 跳过，这里不允许跳过未知操作。 */
final class Delta {
	private Delta() {
	}

	// 操作字段号最大为 6，扩展 Tag 必然不是已知操作。0 仅能用作结束符。
	static int field(int last, int tag) {
		int delta = (tag & IByteBuffer.ID_MASK) >> IByteBuffer.TAG_SHIFT;
		if (delta == 0)
			throw new IllegalStateException("invalid delta tag " + tag + " after field " + last);
		return last + delta;
	}

	static void checkType(int tag, int expected) {
		if ((tag & IByteBuffer.TAG_MASK) != expected)
			throw new IllegalStateException("expected delta type " + expected + ", got tag=" + tag);
	}

	static int listSize(IByteBuffer bb, int tag, int type) {
		checkType(tag, IByteBuffer.LIST);
		int header = bb.ReadByte();
		checkType(header, type);
		return bb.ReadTagSize(header);
	}

	static int mapSize(IByteBuffer bb, int tag, int keyType, int valueType) {
		checkType(tag, IByteBuffer.MAP);
		int header = bb.ReadByte() & 0xff;
		if (header != ((keyType << IByteBuffer.TAG_SHIFT) | valueType))
			throw new IllegalStateException("unexpected delta map types " + header);
		return bb.ReadUIntPositive();
	}
}
