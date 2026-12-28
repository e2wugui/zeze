package Zeze.Raft.RocksRaft;

import java.util.Iterator;
import java.util.function.Consumer;
import Zeze.Serialize.ByteBuffer;

/**
 * Set 容器基类：持久化 PSet 存储，事务内经 getSet 读取含未提交日志的最新值。
 */
public abstract class CollSet<V> extends Collection implements Iterable<V> {
	protected CollSet() {
	}

	protected CollSet(int variableId) {
		super(variableId);
	}

	public org.pcollections.PSet<V> set = Zeze.Collections.Persistents.set();

	public abstract boolean add(V item);

	public abstract boolean remove(V item);

	public abstract void clear();

	public final org.pcollections.PSet<V> getSet() {
		if (isManaged()) {
			var t = Transaction.getCurrent();
			if (t == null)
				return set;
			Log log = t.getLog(requireParent().objectId() + variableId());
			if (log == null)
				return set;
			@SuppressWarnings("unchecked")
			var setLog = (LogSet<V>)log;
			return setLog.getValue();
		}
		return set;
	}

	public final int size() {
		return getSet().size();
	}

	public final boolean Contains(V v) {
		return getSet().contains(v);
	}

	@Override
	public Iterator<V> iterator() {
		return getSet().iterator();
	}

	@Override
	public void forEach(Consumer<? super V> action) {
		getSet().forEach(action);
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildString(sb, getSet());
		return sb.toString();
	}
}
