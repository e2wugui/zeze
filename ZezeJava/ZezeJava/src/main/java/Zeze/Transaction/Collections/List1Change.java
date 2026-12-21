package Zeze.Transaction.Collections;

import java.util.ArrayList;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PList1 的变更日志载荷：借用最终有序操作序列用于监听与同步编码。 */
public class List1Change<V> extends BeanChange {
	protected final List1Meta<V> meta;
	protected final ArrayList<ListOp<V>> operations;

	public List1Change(int varId, @Nullable Bean source, List1Meta<V> meta, @Nullable ArrayList<ListOp<V>> operations) {
		super(varId, source);
		this.meta = meta;
		this.operations = operations != null ? operations : new ArrayList<>();
	}

	public final ArrayList<ListOp<V>> getOperations() {
		return operations;
	}

	@Override
	public void encode(ByteBuffer bb) {
		ListDeltaCodec.encodeValues(bb, operations, meta.valueCodec);
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" operations:");
		ByteBuffer.BuildSortedString(sb, operations);
		return sb.toString();
	}
}
