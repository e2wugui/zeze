package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;

import org.jspecify.annotations.Nullable;

/** PSet1 的事务增量状态：modified 中的值非 null 表示加入，null 表示删除。 */
final class TrackedSetTxnLog<V> extends SetTxnLog<V> {
	private static final Object PRESENT = new Object();

	private @Nullable HashMap<V, @Nullable Object> modified;

	TrackedSetTxnLog(PSet<V> source, org.pcollections.PSet<V> value) {
		super(source, value);
	}

	@Nullable HashMap<V, @Nullable Object> getModified() {
		return modified;
	}

	private HashMap<V, @Nullable Object> modifiedForWrite(int expectedSize) {
		return modified != null ? modified : (modified = HashMap.newHashMap(expectedSize));
	}

	@Override
	public boolean add(V item) {
		if (!super.add(item))
			return false;
		modifiedForWrite(1).put(item, PRESENT);
		return true;
	}

	@Override
	public boolean addAll(Collection<? extends V> c) {
		return updateAll(c, true);
	}

	@Override
	public boolean remove(V item) {
		if (!super.remove(item))
			return false;
		modifiedForWrite(1).put(item, null);
		return true;
	}

	@Override
	public boolean removeAll(Collection<? extends V> c) {
		return updateAll(c, false);
	}

	private boolean updateAll(Collection<? extends V> c, boolean add) {
		var next = getValue();
		ArrayList<V> changed = null;
		for (V item : c) {
			var updated = add ? next.plus(item) : next.minus(item);
			if (updated != next) {
				if (changed == null)
					changed = new ArrayList<>();
				changed.add(item);
				next = updated;
			}
		}
		if (changed == null)
			return false;
		// 输入可能是集合自身或其实时视图，发布新集合前须完成遍历。
		var m = modifiedForWrite(changed.size());
		for (V item : changed)
			m.put(item, add ? PRESENT : null);
		setValue(next);
		return true;
	}

	public void clear() {
		var exist = getValue();
		if (!exist.isEmpty())
			for (V e : exist)
				modifiedForWrite(exist.size()).put(e, null);
		super.clear();
	}

	private void merge(TrackedSetTxnLog<V> from) {
		if (from.modified != null && !from.modified.isEmpty())
			modifiedForWrite(from.modified.size()).putAll(from.modified);
	}

	@Override
	protected void mergeFrom(CollectionTxnLog<?> child) {
		super.mergeFrom(child);
		//noinspection unchecked
		merge((TrackedSetTxnLog<V>)child);
	}

	@Override
	public boolean hasDelta() {
		return true;
	}

	@Override
	public TrackedSetTxnLog<V> beginSavepoint() {
		return new TrackedSetTxnLog<>(source, getValue());
	}
}
