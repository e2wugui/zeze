package Zeze.Transaction.Collections;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import Zeze.Collections.Persistents;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper.CodecFuncs;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Util.OutInt;
import org.pcollections.PVector;

/** List1 和 List2 共用的增量协议。仅编码时合并连续操作，监听器仍可读取原操作序列。 */
final class ListDeltaCodec {
	private static final int CLEAR = 1;
	private static final int OPERATIONS = 2;
	private static final int CHANGED = 3; // 仅 List2

	// Operation 内部字段号，与监听器 ListOp 的操作码分开。
	private static final int ADD = 1;
	private static final int MODIFY = 2;
	private static final int REMOVE = 3;
	private static final int VALUE = 4;
	private static final int VALUES = 5;
	private static final int COUNT = 6;

	private ListDeltaCodec() {
	}

	static <V> void encodeValues(ByteBuffer bb, List<ListOp<V>> ops, CodecFuncs<V> codec) {
		encodeOperations(bb, ops, codec.encodeType, codec.encoder);
		bb.WriteByte(0);
	}

	static <V extends Bean> void encodeBeans(ByteBuffer bb, List<ListOp<V>> ops, int type, Map<BeanChange, OutInt> edits) {
		int last = encodeOperations(bb, ops, type, (out, value) -> value.encode(out));
		if (!edits.isEmpty()) {
			bb.WriteTag(last, CHANGED, IByteBuffer.MAP);
			bb.WriteMapType(edits.size(), IByteBuffer.INTEGER, IByteBuffer.BEAN);
			for (var e : edits.entrySet()) {
				bb.WriteInt(e.getValue().value);
				e.getKey().encode(bb);
			}
		}
		bb.WriteByte(0);
	}

	private static int runEnd(List<? extends ListOp<?>> ops, int start) {
		var first = ops.get(start);
		int end = start + 1;
		while (end < ops.size()) {
			var next = ops.get(end);
			int offset = first.op == ListOp.OP_REMOVE ? 0 : end - start;
			if (next.op != first.op || next.index != (long)first.index + offset)
				break;
			end++;
		}
		return end;
	}

	// 只读操作和下标确定批次数；不改监听器的 ListOp，也不预编码值。
	private static <V> int encodeOperations(ByteBuffer bb, List<ListOp<V>> ops, int type, BiConsumer<ByteBuffer, V> encoder) {
		boolean clear = !ops.isEmpty() && ops.getFirst().op == ListOp.OP_CLEAR;
		int start = clear ? 1 : 0;
		int last = 0;
		if (clear) {
			last = bb.WriteTag(0, CLEAR, IByteBuffer.INTEGER);
			bb.WriteBool(true);
		}
		if (start == ops.size())
			return last;
		int runs = 0;
		for (int i = start; i < ops.size(); i = runEnd(ops, i))
			runs++;
		last = bb.WriteTag(last, OPERATIONS, IByteBuffer.LIST);
		bb.WriteListType(runs, IByteBuffer.BEAN);
		for (int end; start < ops.size(); start = end) {
			var op = ops.get(start);
			end = runs == 1 ? ops.size() : runEnd(ops, start);
			int indexField = switch (op.op) {
				case ListOp.OP_ADD -> ADD;
				case ListOp.OP_MODIFY -> MODIFY;
				case ListOp.OP_REMOVE -> REMOVE;
				default -> throw new IllegalStateException("invalid list operation " + op.op);
			};
			bb.WriteTag(0, indexField, IByteBuffer.INTEGER);
			bb.WriteInt(op.index);
			int count = end - start;
			if (indexField == REMOVE) {
				if (count > 1) {
					bb.WriteTag(indexField, COUNT, IByteBuffer.INTEGER);
					bb.WriteInt(count);
				}
			} else if (count == 1) {
				bb.WriteTag(indexField, VALUE, type);
				encoder.accept(bb, op.requireValue());
			} else {
				bb.WriteTag(indexField, VALUES, IByteBuffer.LIST);
				bb.WriteListType(count, type);
				for (int i = start; i < end; i++)
					encoder.accept(bb, ops.get(i).requireValue());
			}
			bb.WriteByte(0);
		}
		return last;
	}

	static <V> PVector<V> apply(IByteBuffer bb, PList<V> target, int type) {
		// 保留原持久化向量，完整读完后再发布结构变更。元素的原位修改仍可能部分生效。
		var items = target.list;
		int field = 0;
		for (int tag; (tag = bb.ReadByte()) != 0; ) {
			field = Delta.field(field, tag);
			switch (field) {
			case CLEAR:
				Delta.checkType(tag, IByteBuffer.INTEGER);
				long clear = bb.ReadLong();
				if (clear == 1)
					items = Persistents.vector();
				else if (clear != 0)
					throw new IllegalStateException("invalid list clear flag " + clear);
				break;
			case OPERATIONS:
				for (int n = Delta.listSize(bb, tag, IByteBuffer.BEAN); n > 0; n--)
					items = applyOperation(bb, target, items, type);
				break;
			case CHANGED:
				target.applyChanged(items, tag, bb);
				break;
			default:
				throw new IllegalStateException("unknown list delta field " + field);
			}
		}
		return items;
	}

	// INTEGER 是有符号 long。先校验范围再窄化，避免高位截断为合法下标。
	private static int readIndex(IByteBuffer bb) {
		long value = bb.ReadLong();
		if (value < 0 || value > Integer.MAX_VALUE)
			throw new IllegalStateException("invalid list index or count " + value);
		return (int)value;
	}

	private static <V> PVector<V> applyOperation(IByteBuffer bb, PList<V> target, PVector<V> items, int type) {
		int tag = bb.ReadByte();
		int op = Delta.field(0, tag);
		if (op > REMOVE)
			throw new IllegalStateException("expected list index field, got " + op);
		Delta.checkType(tag, IByteBuffer.INTEGER);
		int index = readIndex(bb);
		tag = bb.ReadByte();
		int count = 1;
		if (op == REMOVE) {
			if (tag != 0) {
				if (Delta.field(op, tag) != COUNT)
					throw new IllegalStateException("unexpected list remove argument");
				Delta.checkType(tag, IByteBuffer.INTEGER);
				count = readIndex(bb);
				tag = bb.ReadByte();
			}
			if (tag != 0 || count == 0)
				throw new IllegalStateException("invalid list remove operation");
			if (index > items.size() - count)
				throw new IndexOutOfBoundsException(index);
			for (int i = 0; i < count; i++)
				items = items.minus(index);
			return items;
		}
		switch (Delta.field(op, tag)) {
		case VALUE:
			Delta.checkType(tag, type);
			break;
		case VALUES:
			count = Delta.listSize(bb, tag, type);
			if (count == 0)
				throw new IllegalStateException("empty list operation");
			break;
		default:
			throw new IllegalStateException("expected list value or values");
		}
		boolean add = op == ADD;
		if (add ? index > items.size() || count > Integer.MAX_VALUE - items.size() : index > items.size() - count)
			throw new IndexOutOfBoundsException(index);
		for (int i = 0; i < count; i++) {
			V value = target.readDeltaValue(bb);
			items = add ? items.plus(index + i, value) : items.with(index + i, value);
		}
		if (bb.ReadByte() != 0)
			throw new IllegalStateException("expected end of list operation");
		return items;
	}

	static void applyChanged(PVector<? extends Bean> items, int tag, IByteBuffer bb) {
		// 原位修改使用结构操作结束后的最终下标。
		for (int n = Delta.mapSize(bb, tag, IByteBuffer.INTEGER, IByteBuffer.BEAN); n > 0; n--)
			items.get(readIndex(bb)).applyDelta(bb);
	}
}
