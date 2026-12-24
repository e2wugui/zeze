package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collection;
import java.util.RandomAccess;

/** 持有有序结构增量的 List 事务状态，由 List1 与 List2 共用。 */
class TrackedListTxnLog<V> extends ListTxnLog<V> {
	// 单次写入通常仅产生一条操作，批量写入按需预扩容。
	protected final ArrayList<ListOp<V>> operations = new ArrayList<>(1);

	TrackedListTxnLog(PList<V> source, org.pcollections.PVector<V> value) {
		super(source, value);
	}

	@Override
	public TrackedListTxnLog<V> beginSavepoint() {
		return new TrackedListTxnLog<>(source, getValue());
	}

	@Override
	public final boolean hasDelta() {
		return true;
	}

	public ArrayList<ListOp<V>> getOperations() {
		return operations;
	}

	@Override
	public boolean add(V item) {
		int index = getValue().size();
		super.add(item);
		operations.add(new ListOp<>(ListOp.OP_ADD, index, item));
		return true;
	}

	@Override
	public boolean addAll(Collection<? extends V> items) {
		int index = getValue().size();
		if (!super.addAll(items))
			return false;
		var list = getValue();
		operations.ensureCapacity(operations.size() + list.size() - index);
		// 输入可以是列表的实时视图，增量应以实际追加的区间为准。
		if (list instanceof RandomAccess) {
			for (int n = list.size(); index < n; ++index)
				noteAppend(index, list.get(index));
		} else {
			for (var it = list.listIterator(index); it.hasNext(); ++index)
				noteAppend(index, it.next());
		}
		return true;
	}

	protected void noteAppend(int index, V item) {
		operations.add(new ListOp<>(ListOp.OP_ADD, index, item));
	}

	@Override
	public void clear() {
		super.clear();
		operations.clear();
		operations.add(new ListOp<>(ListOp.OP_CLEAR, 0, null));
	}

	@Override
	public void add(int index, V item) {
		super.add(index, item);
		operations.add(new ListOp<>(ListOp.OP_ADD, index, item));
	}

	@Override
	public V set(int index, V item) {
		V old = super.set(index, item);
		operations.add(new ListOp<>(ListOp.OP_MODIFY, index, item));
		return old;
	}

	@Override
	public V remove(int index) {
		V old = super.remove(index);
		operations.add(new ListOp<>(ListOp.OP_REMOVE, index, null));
		return old;
	}

	private void merge(TrackedListTxnLog<V> from) {
		if (!from.operations.isEmpty()) {
			if (from.operations.getFirst().op == ListOp.OP_CLEAR)
				operations.clear();
			operations.addAll(from.operations);
		}
	}

	@Override
	protected void mergeFrom(CollectionTxnLog<?> child) {
		super.mergeFrom(child);
		//noinspection unchecked
		merge((TrackedListTxnLog<V>)child);
	}

}
