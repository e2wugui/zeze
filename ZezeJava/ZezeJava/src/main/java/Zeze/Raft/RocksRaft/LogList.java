package Zeze.Raft.RocksRaft;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.RandomAccess;
import Zeze.Collections.Persistents;
import org.jspecify.annotations.Nullable;
import org.pcollections.PVector;

/**
 * List 容器日志基类：在 LogBean 之上携带容器的当前值（PVector）与结构操作 OpLog 序列。
 */
public abstract class LogList<V> extends LogBean {
	private PVector<V> value = Persistents.vector();
	private boolean liveValue; // true 表示 value 已绑定活容器视图（区别于未 setValue 或刚 decode）。
	protected final ArrayList<OpLog<V>> opLogs = new ArrayList<>();

	protected static final class OpLog<V> {
		static final int OP_MODIFY = 0;
		static final int OP_ADD = 1;
		static final int OP_REMOVE = 2;
		static final int OP_CLEAR = 3;

		final int op;
		final int index;
		final @Nullable V value;

		OpLog(int op, int index, @Nullable V value) {
			this.op = op;
			this.index = index;
			this.value = value;
		}

		V requireValue() {
			var v = value;
			if (v == null)
				throw new IllegalStateException("OpLog value is null for op=" + op);
			return v;
		}

		@Override
		public String toString() {
			return "{" + op + ',' + index + ',' + value + '}';
		}
	}

	public LogList(int typeId) {
		super(typeId);
	}

	final PVector<V> getValue() {
		return value;
	}

	final void setValue(PVector<V> value) {
		this.value = value;
		liveValue = true;
	}

	final boolean hasLiveValue() {
		return liveValue;
	}

	final void clearLiveValue() {
		liveValue = false;
	}

	final void copyValueFrom(LogList<V> src) {
		value = src.value;
		liveValue = src.liveValue;
	}

	protected final ArrayList<OpLog<V>> getOpLogs() {
		return opLogs;
	}

	protected final void mergeOpLogs(LogList<V> from) {
		if (!from.opLogs.isEmpty()) {
			if (from.opLogs.getFirst().op == OpLog.OP_CLEAR)
				opLogs.clear();
			opLogs.addAll(from.opLogs);
		}
	}

	// 可变方法非 final，供 LogList2 覆写以同步维护 addSet。
	@SuppressWarnings("ConstantConditions") // 公开边界拒绝 null 元素并抛 IllegalArgumentException
	public void add(V item) {
		if (item == null)
			throw new IllegalArgumentException("null item");
		var list = getValue();
		setValue(list.plus(item));
		opLogs.add(new OpLog<>(OpLog.OP_ADD, list.size(), item));
	}

	public boolean addAll(Collection<? extends V> items) {
		var cur = getValue();
		int addIndex = cur.size();
		var list = cur.plusAll(items);
		if (list == cur)
			return false;
		setValue(list);
		opLogs.ensureCapacity(opLogs.size() + items.size());
		if (items instanceof List<? extends V> src && src instanceof RandomAccess) {
			for (int i = 0, n = src.size(); i < n; i++)
				opLogs.add(new OpLog<>(OpLog.OP_ADD, addIndex++, src.get(i)));
		} else {
			for (var item : items)
				opLogs.add(new OpLog<>(OpLog.OP_ADD, addIndex++, item));
		}
		return true;
	}

	public final boolean remove(V item) {
		var index = getValue().indexOf(item);
		if (index < 0)
			return false;
		remove(index);
		return true;
	}

	public void clear() {
		setValue(Persistents.vector());
		opLogs.clear();
		opLogs.add(new OpLog<>(OpLog.OP_CLEAR, 0, null));
	}

	public void add(int index, V item) {
		setValue(getValue().plus(index, item));
		opLogs.add(new OpLog<>(OpLog.OP_ADD, index, item));
	}

	public V set(int index, V item) {
		var list = getValue();
		var old = list.get(index);
		setValue(list.with(index, item));
		opLogs.add(new OpLog<>(OpLog.OP_MODIFY, index, item));
		return old;
	}

	public V remove(int index) {
		var list = getValue();
		var old = list.get(index);
		setValue(list.minus(index));
		opLogs.add(new OpLog<>(OpLog.OP_REMOVE, index, old));
		return old;
	}

	@Override
	public void collect(Changes changes, Bean recent, Log vlog) {
		throw new UnsupportedOperationException("Collect Not Implement.");
	}
}
