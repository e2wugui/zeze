package Zeze.Raft.RocksRaft;

import Zeze.Collections.Persistents;
import org.pcollections.PSet;

/**
 * Set 容器日志基类：在 LogBean 之上携带容器的当前值（PSet）。
 */
public abstract class LogSet<V> extends LogBean {
	private PSet<V> value = Persistents.set();

	public LogSet(int typeId) {
		super(typeId);
	}

	public final PSet<V> getValue() {
		return value;
	}

	public final void setValue(PSet<V> value) {
		this.value = value;
	}

	@Override
	public void collect(Changes changes, Bean recent, Log vlog) {
		throw new UnsupportedOperationException("Collect Not Implement.");
	}
}
