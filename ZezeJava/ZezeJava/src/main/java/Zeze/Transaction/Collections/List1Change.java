package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import org.jspecify.annotations.Nullable;

/** PList1 的变更日志载荷：借用最终有序操作序列用于监听与同步编码。 */
public final class List1Change<V> extends BeanChange {
	private final List1Meta<V> meta;
	private final List<ListOp<V>> operations;

	public List1Change(int varId, @Nullable Bean source, List1Meta<V> meta, @Nullable ArrayList<ListOp<V>> operations) {
		super(varId, source);
		this.meta = meta;
		this.operations = operations != null ? operations : Collections.emptyList();
	}

	public int getOperationCount() {
		return operations.size();
	}

	public ListOp<V> getOperation(int index) {
		return operations.get(index);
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
