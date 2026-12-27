package Zeze.Transaction.Collections;

/** 持久化 SortedMap 的事务状态，供追踪与非追踪事务共用。 */
class SortedMapTxnLog<K extends Comparable<K>, V> extends MapTxnLogBase<K, V, PSortedMap<K, V>> {
	protected SortedMapTxnLog(PSortedMap<K, V> source, org.pcollections.PSortedMap<K, V> value) {
		super(source, value);
	}

	@Override
	public SortedMapTxnLog<K, V> beginSavepoint() {
		return new SortedMapTxnLog<>(source, getValue());
	}

	@Override
	public final org.pcollections.PSortedMap<K, V> getValue() {
		// PSortedMap 的 plus、plusAll、minus 保持有序映射类型。
		return (org.pcollections.PSortedMap<K, V>)super.getValue();
	}

	@Override
	final org.pcollections.PSortedMap<K, V> emptyMap() {
		var comparator = getValue().comparator();
		return comparator != null ? org.pcollections.TreePMap.empty(comparator) : org.pcollections.Empty.sortedMap();
	}

	@Override
	public final void commit() {
		source.map = getValue();
	}
}
