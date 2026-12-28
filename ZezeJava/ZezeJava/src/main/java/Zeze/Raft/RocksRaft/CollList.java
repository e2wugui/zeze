package Zeze.Raft.RocksRaft;

import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.function.Consumer;
import Zeze.Serialize.ByteBuffer;
import org.pcollections.PVector;

/**
 * List 容器基类：持久化 PVector 存储，事务内经 getList 读取含未提交日志的最新值。
 */
public abstract class CollList<V> extends Collection implements Iterable<V> {
	protected CollList() {
	}

	protected CollList(int variableId) {
		super(variableId);
	}

	public PVector<V> list = Zeze.Collections.Persistents.vector();

	public abstract boolean add(V item);

	public abstract boolean remove(V item);

	public abstract void clear();

	public abstract V set(int index, V item);

	public abstract void add(int index, V item);

	public abstract V remove(int index);

	public final PVector<V> getList() {
		if (isManaged()) {
			var t = Transaction.getCurrent();
			if (t == null)
				return list;
			Log log = t.getLog(requireParent().objectId() + variableId());
			if (log == null)
				return list;
			@SuppressWarnings("unchecked")
			var listLog = (LogList<V>)log;
			return listLog.getValue();
		}
		return list;
	}

	public final boolean isEmpty() {
		return getList().isEmpty();
	}

	public final int size() {
		return getList().size();
	}

	public final boolean contains(V v) {
		return getList().contains(v);
	}

	public int indexOf(V o) {
		return getList().indexOf(o);
	}

	public int lastIndexOf(V o) {
		return getList().lastIndexOf(o);
	}

	public V get(int index) {
		return getList().get(index);
	}

	@Override
	public Iterator<V> iterator() {
		return new Iterator<>() {
			private PVector<V> expected = getList();
			private final Iterator<V> it = expected.iterator();
			private int cursor;
			private int lastReturnedIndex = -1;

			@Override
			public boolean hasNext() {
				return it.hasNext();
			}

			@Override
			public V next() {
				var value = it.next();
				lastReturnedIndex = cursor++;
				return value;
			}

			@Override
			public void remove() {
				if (lastReturnedIndex < 0)
					throw new IllegalStateException();
				if (getList() != expected)
					throw new ConcurrentModificationException("structural modification during iteration");
				// 删除当前坐标中的返回位置；自身删除后下一次next的坐标同步左移。
				CollList.this.remove(lastReturnedIndex);
				cursor = lastReturnedIndex;
				expected = getList();
				lastReturnedIndex = -1;
			}
		};
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildString(sb, getList());
		return sb.toString();
	}

	@Override
	public void forEach(Consumer<? super V> action) {
		getList().forEach(action);
	}
}
