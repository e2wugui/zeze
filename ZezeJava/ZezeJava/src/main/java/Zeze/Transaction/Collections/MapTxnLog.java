package Zeze.Transaction.Collections;

/** 持久化 Map 的事务状态，供追踪与非追踪事务共用。 */
class MapTxnLog<K, V> extends MapTxnLogBase<K, V, PMap<K, V>> {
	protected MapTxnLog(PMap<K, V> source, org.pcollections.PMap<K, V> value) {
		super(source, value);
	}

	@Override
	public MapTxnLog<K, V> beginSavepoint() {
		return new MapTxnLog<>(source, getValue());
	}

	@Override
	final org.pcollections.PMap<K, V> emptyMap() {
		return Zeze.Collections.Persistents.map();
	}

	@Override
	public final void commit() {
		source.map = getValue();
	}
}
