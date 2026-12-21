package Zeze.Transaction.Collections;

import java.util.Collection;

import Zeze.Collections.Persistents;

/** 持久化 Set 的事务状态，不承担编解码职责。 */
public class SetTxnLog<V> extends CollectionTxnLog<PSet<V>> {
	private org.pcollections.PSet<V> value;

	protected SetTxnLog(PSet<V> source, org.pcollections.PSet<V> value) {
		super(source);
		this.value = value;
	}

	@Override
	public boolean hasDelta() {
		return false;
	}

	@Override
	public SetTxnLog<V> beginSavepoint() {
		return new SetTxnLog<>(source, getValue());
	}

	public final org.pcollections.PSet<V> getValue() {
		return value;
	}

	final void setValue(org.pcollections.PSet<V> value) {
		this.value = value;
	}

	@Override
	protected void mergeFrom(CollectionTxnLog<?> child) {
		//noinspection unchecked
		value = ((SetTxnLog<V>)child).value;
	}

	@Override
	public final void commit() {
		source.set = value;
	}

	public boolean add(V item) {
		var next = value.plus(item);
		if (next == value)
			return false;
		value = next;
		return true;
	}

	public boolean addAll(Collection<? extends V> items) {
		// MapPSet.plusAll 恒创建新包装，逐项 plus 才能保留无变更时的同一实例判定。
		var next = value;
		for (V item : items)
			next = next.plus(item);
		if (next == value)
			return false;
		value = next;
		return true;
	}

	public boolean remove(V item) {
		var next = value.minus(item);
		if (next == value)
			return false;
		value = next;
		return true;
	}

	public boolean removeAll(Collection<? extends V> items) {
		var next = value;
		for (V item : items)
			next = next.minus(item);
		if (next == value)
			return false;
		value = next;
		return true;
	}

	public void clear() {
		value = Persistents.set();
	}
}
