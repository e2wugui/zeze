package Zeze.Transaction.Collections;

import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.ChangeCaptureMode;
import org.jspecify.annotations.Nullable;
import org.pcollections.Empty;
import org.pcollections.TreePMap;

/** 事务 SortedMap（1系）：Comparable 键，不可变值按值拷贝记账。 */
public class PSortedMap1<K extends Comparable<K>, V> extends PSortedMap<K, V> {
	protected final SortedMap1Meta<K, V> meta;

	public PSortedMap1(Class<K> keyClass, Class<V> valueClass) {
		this(0, SortedMap1Meta.get(keyClass, valueClass));
	}

	public PSortedMap1(SortedMap1Meta<K, V> meta) {
		this(0, meta);
	}

	public PSortedMap1(int variableId, SortedMap1Meta<K, V> meta) {
		super(variableId);
		this.meta = meta;
	}

	public SortedMap1Meta<K, V> getMeta() {
		return meta;
	}

	@Override
	public ByteBuffer encodeKey(K key) {
		var bb = ByteBuffer.Allocate();
		meta.keyEncoder.accept(bb, key);
		return bb;
	}

	@Override
	public K decodeKey(ByteBuffer bb) {
		return meta.keyDecoder.apply(bb);
	}

	@Override
	public @Nullable V put(K key, V value) {
		//noinspection ConstantValue
		if (key == null)
			throw new IllegalArgumentException("null key");
		//noinspection ConstantValue
		if (value == null)
			throw new IllegalArgumentException("null value");

		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (SortedMapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			return mapLog.put(key, value);
		}
		var exist = map.get(key);
		map = map.plus(key, value);
		return exist;
	}

	/** 操作期间输入内容须保持稳定。若视图会随目标写入而变化，调用方须先按原迭代顺序复制，否则可能遗漏事务增量。 */
	@Override
	public void putAll(Map<? extends K, ? extends V> m) {
		if (m.isEmpty())
			return;
		if (m instanceof PSortedMap1)
			m = ((PSortedMap1<? extends K, ? extends V>)m).getMap(); // 捕获不可变快照

		for (var e : m.entrySet()) {
			if (e.getKey() == null)
				throw new IllegalArgumentException("null key");
			if (e.getValue() == null)
				throw new IllegalArgumentException("null value");
		}

		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (SortedMapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			mapLog.putAll(m);
		} else
			map = map.plusAll(m);
	}

	@Override
	public @Nullable V remove(Object key) {
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (SortedMapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			//noinspection unchecked
			return mapLog.remove((K)key);
		}
		// noinspection unchecked
		V exist = map.get((K)key);
		map = map.minus(key);
		return exist;
	}

	@Override
	public boolean remove(Entry<K, V> item) {
		K k = item.getKey();
		V v = item.getValue();
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (SortedMapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			return mapLog.remove(k, v);
		}
		V exist = map.get(k);
		if (exist != null && exist.equals(v)) {
			map = map.minus(k);
			return true;
		}
		return false;
	}

	@Override
	public void clear() {
		if (isEmpty())
			return;
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (SortedMapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			mapLog.clear();
		} else {
			var comparator = map.comparator();
			map = comparator != null ? TreePMap.empty(comparator) : Empty.sortedMap();
		}
	}

	@Override
	protected void applyDeltaImpl(IByteBuffer bb) {
		map = (org.pcollections.PSortedMap<K, V>)MapDeltaCodec.applyValues(bb, map, meta, meta.valueCodec);
	}

	public void assign(PSortedMap1<K, V> pmap) {
		if (this == pmap)
			return;
		var items = pmap.getMap();
		if (items.isEmpty()) {
			clear();
			return;
		}
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (SortedMapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			if (!mapLog.getValue().isEmpty())
				mapLog.clear();
			mapLog.putAll(items);
		} else
			map = items;
	}

	/**
	 * 整体替换内容，写入前校验所有键值。直接传入自身时不做任何操作。
	 * 输入不得是依赖当前集合的实时视图（如 {@code Collections.unmodifiableMap(this)}），
	 * 否则结果未定义。受管状态下清空目标会同时清空视图。
	 */
	public void assignData(Map<? extends K, ? extends V> dataMap) {
		if (dataMap == this)
			return;
		if (dataMap.isEmpty()) {
			clear();
			return;
		}
		dataMap.forEach((k, v) -> {
			if (k == null)
				throw new IllegalArgumentException("null key");
			if (v == null)
				throw new IllegalArgumentException("null value");
		});
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (SortedMapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			if (!mapLog.getValue().isEmpty())
				mapLog.clear();
			mapLog.putAll(dataMap);
		} else {
			var comparator = map.comparator();
			org.pcollections.PSortedMap<K, V> empty = comparator != null ? TreePMap.empty(comparator) : Empty.sortedMap();
			map = empty.plusAll(dataMap);
		}
	}

	@Override
	public PSortedMap1<K, V> copy() {
		var copy = new PSortedMap1<>(meta);
		copy.map = getMap();
		return copy;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var tmp = getMap();
		bb.WriteUInt(tmp.size());
		var keyEncoder = meta.keyEncoder;
		var valueEncoder = meta.valueCodec.encoder;
		for (var e : tmp.entrySet()) {
			keyEncoder.accept(bb, e.getKey());
			valueEncoder.accept(bb, e.getValue());
		}
	}

	@Override
	public void decode(IByteBuffer bb) {
		clear();
		var keyDecoder = meta.keyDecoder;
		var valueDecoder = meta.valueCodec.decoder;
		for (int i = bb.ReadUIntPositive(); i > 0; i--) {
			K k = keyDecoder.apply(bb);
			V v = valueDecoder.apply(bb);
			put(k, v);
		}
	}

	@Override
	public TransactionLog createLog(ChangeCaptureMode mode) {
		return mode == ChangeCaptureMode.NONE ? new SortedMapTxnLog<>(this, map)
			: new TrackedSortedMapTxnLog<>(this, map);
	}

	@Override
	public BeanChange createChange(@Nullable TransactionLog finalLog) {
		if (finalLog == null)
			return new SortedMap1Change<>(variableId(), this, meta, null);
		//noinspection unchecked
		var delta = (TrackedSortedMapTxnLog<K, V>)finalLog;
		return new SortedMap1Change<>(variableId(), this, meta, delta.getModified());
	}
}
