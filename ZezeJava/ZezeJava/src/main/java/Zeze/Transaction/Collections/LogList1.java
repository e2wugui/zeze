package Zeze.Transaction.Collections;

import java.util.ArrayList;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PList1 的变更日志载荷：借用最终有序操作序列用于监听与同步编码。 */
public class LogList1<V> extends LogBean {
	protected final List1Meta<V> meta;
	protected final ArrayList<ListOp<V>> opLogs;

	public LogList1(int varId, @Nullable Bean source, List1Meta<V> meta, @Nullable ArrayList<ListOp<V>> operations) {
		super(varId, source);
		this.meta = meta;
		opLogs = operations != null ? operations : new ArrayList<>();
	}

	public final ArrayList<ListOp<V>> getOpLogs() {
		return opLogs;
	}

	@Override
	public void encode(ByteBuffer bb) {
		ListDeltaCodec.encodeValues(bb, opLogs, meta.valueCodec);
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" opLogs:");
		ByteBuffer.BuildSortedString(sb, opLogs);
		return sb.toString();
	}
}
