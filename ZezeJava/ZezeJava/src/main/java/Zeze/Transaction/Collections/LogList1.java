package Zeze.Transaction.Collections;

import java.util.ArrayList;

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

	@Override
	public int wireType() {
		return IByteBuffer.BYTES;
	}

	@Override
	public boolean isFramedDelta() {
		return true;
	}

	public final ArrayList<OpLog<V>> getOpLogs() {
		return opLogs;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var encoder = meta.valueCodec.encoder;
		bb.WriteUInt(opLogs.size());
		for (var opLog : opLogs) {
			bb.WriteUInt(opLog.op);
			if (opLog.op < OpLog.OP_CLEAR) {
				bb.WriteUInt(opLog.index);
				if (opLog.op < OpLog.OP_REMOVE)
					encoder.accept(bb, opLog.requireValue());
			}
		}
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" opLogs:");
		ByteBuffer.BuildSortedString(sb, opLogs);
		return sb.toString();
	}
}
