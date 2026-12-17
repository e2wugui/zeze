package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.function.BiConsumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PList1 的变更日志载荷：借用最终有序操作序列用于监听与同步编码。 */
public class LogList1<V> extends LogBean {
	public static final class OpLog<V> {
		public static final int OP_MODIFY = 0; // op+index+value
		public static final int OP_ADD = 1;    // op+index+value
		public static final int OP_REMOVE = 2; // op+index
		public static final int OP_CLEAR = 3;  // op

		public final int op;
		public final int index;
		public final @Nullable V value;

		OpLog(int op, int index, @Nullable V value) {
			this.op = op;
			this.index = index;
			this.value = value;
		}

		V requireValue() {
			var item = value;
			if (item == null)
				throw new IllegalStateException("list operation " + op + " requires a value at index " + index);
			return item;
		}

		@Override
		public String toString() {
			return "{" + op + ',' + index + ',' + value + '}';
		}
	}

	protected final List1Meta<V> meta;
	protected final ArrayList<OpLog<V>> opLogs;

	public LogList1(int varId, @Nullable Bean source, List1Meta<V> meta, @Nullable ArrayList<OpLog<V>> operations) {
		super(varId, source);
		this.meta = meta;
		opLogs = operations != null ? operations : new ArrayList<>();
	}

	public final ArrayList<OpLog<V>> getOpLogs() {
		return opLogs;
	}

	@Override
	public void encode(ByteBuffer bb) {
		encodeOperations(bb, opLogs, meta.valueCodec.encodeType, meta.valueCodec.encoder);
		bb.WriteByte(0);
	}

	private static int runEnd(ArrayList<? extends OpLog<?>> ops, int start) {
		var first = ops.get(start);
		int end = start + 1;
		while (end < ops.size()) {
			var next = ops.get(end);
			int offset = first.op == OpLog.OP_REMOVE ? 0 : end - start;
			if (next.op != first.op || next.index != (long)first.index + offset)
				break;
			end++;
		}
		return end;
	}

	// 只读操作和下标确定批次数；不改监听器的 OpLog，也不预编码值。
	static <V> int encodeOperations(ByteBuffer bb, ArrayList<OpLog<V>> ops, int type, BiConsumer<ByteBuffer, V> encoder) {
		boolean clear = !ops.isEmpty() && ops.getFirst().op == OpLog.OP_CLEAR;
		int start = clear ? 1 : 0;
		int last = 0;
		if (clear) {
			last = bb.WriteTag(0, 1, IByteBuffer.INTEGER);
			bb.WriteBool(true);
		}
		if (start == ops.size())
			return last;
		int runs = 0;
		for (int i = start; i < ops.size(); i = runEnd(ops, i))
			runs++;
		last = bb.WriteTag(last, 2, IByteBuffer.LIST);
		bb.WriteListType(runs, IByteBuffer.BEAN);
		for (int end; start < ops.size(); start = end) {
			var op = ops.get(start);
			end = runs == 1 ? ops.size() : runEnd(ops, start);
			int indexField = switch (op.op) {
			case OpLog.OP_ADD -> 1;
			case OpLog.OP_MODIFY -> 2;
			case OpLog.OP_REMOVE -> 3;
			default -> throw new IllegalStateException("invalid list operation " + op.op);
			};
			bb.WriteTag(0, indexField, IByteBuffer.INTEGER);
			bb.WriteInt(op.index);
			int count = end - start;
			if (op.op == OpLog.OP_REMOVE) {
				if (count > 1) {
					bb.WriteTag(indexField, 6, IByteBuffer.INTEGER);
					bb.WriteInt(count);
				}
			} else if (count == 1) {
				bb.WriteTag(indexField, 4, type);
				encoder.accept(bb, op.requireValue());
			} else {
				bb.WriteTag(indexField, 5, IByteBuffer.LIST);
				bb.WriteListType(count, type);
				for (int i = start; i < end; i++)
					encoder.accept(bb, ops.get(i).requireValue());
			}
			bb.WriteByte(0);
		}
		return last;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" opLogs:");
		ByteBuffer.BuildSortedString(sb, opLogs);
		return sb.toString();
	}
}
