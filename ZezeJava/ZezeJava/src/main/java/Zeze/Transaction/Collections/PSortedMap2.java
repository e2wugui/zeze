package Zeze.Transaction.Collections;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Data;
import Zeze.Transaction.Record;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.ChangeCaptureMode;
import org.jspecify.annotations.Nullable;
import org.pcollections.Empty;
import org.pcollections.TreePMap;

/**
 * 事务 SortedMap（2系）：Comparable 键，Bean 值受管。
 * 未受管 Map 可暂存受管值的引用；值仍归原容器所有，不能随临时 Map 再次挂接受管。
 */
public class PSortedMap2<K extends Comparable<K>, V extends Bean> extends PSortedMap<K, V> {
	protected final SortedMap2Meta<K, V> meta;

	public PSortedMap2(Class<K> keyClass, Class<V> valueClass) {
		meta = SortedMap2Meta.get(keyClass, valueClass);
	}

	public PSortedMap2(Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor) {
		meta = SortedMap2Meta.create(keyClass, valueClass, valueCtor);
	}

	public PSortedMap2(SortedMap2Meta<K, V> meta) {
		this.meta = meta;
	}

	public SortedMap2Meta<K, V> getMeta() {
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

	public V createValue() {
		return meta.createValue();
	}

	public V getOrAdd(K key) {
		V exist = get(key);
		if (exist == null) {
			exist = createValue();
			put(key, exist);
		}
		return exist;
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
			// 先取写权限再挂接，避免拒绝路径污染输入 Bean 归属。
			//noinspection unchecked
			var mapLog = (SortedMapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			value.initRootInfoWithRedo(rootInfo, this);
			value.mapKey(key);
			assert parent() != null;
			return mapLog.put(key, value);
		}
		// 未受管容器可以暂存引用，但不能改写其他受管容器拥有的定位信息。
		if (!value.isManaged())
			value.mapKey(key);
		V oldV = map.get(key);
		map = map.plus(key, value);
		return oldV;
	}

	@Override
	public void putAll(Map<? extends K, ? extends V> m) {
		if (m.isEmpty())
			return;
		if (m instanceof PSortedMap2)
			m = ((PSortedMap2<? extends K, ? extends V>)m).getMap(); // 捕获不可变快照
		else
			m = new LinkedHashMap<>(m); // 按输入顺序固定惰性视图的键值引用，供挂接、写入和增量记录共用。

		// 整批通过校验后再写 mapKey 或挂接 Bean。
		for (var e : m.entrySet()) {
			if (e.getKey() == null)
				throw new IllegalArgumentException("null key");
			var value = e.getValue();
			if (value == null)
				throw new IllegalArgumentException("null value");
		}

		if (isManaged()) {
			assert parent() != null;
			//noinspection unchecked
			var mapLog = (SortedMapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			for (var e : m.entrySet()) {
				K k = e.getKey();
				V v = e.getValue();
				// 已受管项由 initRootInfoWithRedo 拒绝并中止事务。
				v.initRootInfoWithRedo(rootInfo, this);
				v.mapKey(k);
			}
			mapLog.putAll(m);
		} else {
			var newMap = map.plusAll(m);
			for (var e : m.entrySet())
				if (!e.getValue().isManaged())
					e.getValue().mapKey(e.getKey());
			map = newMap;
		}
	}

	@Override
	public @Nullable V remove(Object key) {
		if (isManaged()) {
			assert parent() != null;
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
			assert parent() != null;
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
			assert parent() != null;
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
		map = (org.pcollections.PSortedMap<K, V>)MapDeltaCodec.applyBeans(bb, map, meta, this, rootInfo);
	}

	@Override
	protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo root) {
		for (var e : map.entrySet()) {
			var value = e.getValue();
			value.initRootInfo(root, this);
			// 挂接前可能经过多个未受管容器，定位键以最终取得所有权的容器为准。
			value.mapKey(e.getKey());
		}
	}

	@Override
	protected void initChildrenRootInfoWithRedo(Record.RootInfo root) {
		for (var e : map.entrySet()) {
			var value = e.getValue();
			value.initRootInfoWithRedo(root, this);
			value.mapKey(e.getKey());
		}
	}

	@Override
	public PSortedMap2<K, V> copy() {
		// 深拷贝值，避免副本继续引用原记录的受管 Bean。
		var copy = new PSortedMap2<>(meta);
		var source = getMap();
		var comparator = source.comparator();
		org.pcollections.PSortedMap<K, V> newMap = comparator != null
			? TreePMap.empty(comparator) : Empty.sortedMap();
		for (var e : source.entrySet()) {
			//noinspection unchecked
			var value = (V)e.getValue().copy();
			value.mapKey(e.getKey());
			newMap = newMap.plus(e.getKey(), value);
		}
		copy.map = newMap;
		return copy;
	}

	/** 深拷贝元素赋值：2 系值可变，避免两个容器共享同一 Bean 引用。 */
	public void assign(PSortedMap2<K, V> pmap) {
		if (this == pmap)
			return; // 避免自赋值先 clear 导致原内容丢失
		// 先拷贝全部元素，成功后才清空。
		var copy = pmap.copy();
		clear();
		putAll(copy);
	}

	/** 从 Data 映射构造全部元素后整体替换，保持失败原子性。 */
	public <D extends Data> void assignData(Map<K, D> dataMap) {
		if (dataMap.isEmpty()) {
			clear();
			return;
		}
		var copied = new LinkedHashMap<K, V>(((dataMap.size() + 2) / 3) * 4);
		dataMap.forEach((k, d) -> {
			if (k == null)
				throw new IllegalArgumentException("null key");
			if (d == null)
				throw new IllegalArgumentException("null value");
			var v = createValue();
			v.assign(d);
			copied.put(k, v);
		});
		clear();
		putAll(copied);
	}

	@Override
	public void encode(ByteBuffer bb) {
		var tmp = getMap();
		bb.WriteUInt(tmp.size());
		var encoder = meta.keyEncoder;
		for (var e : tmp.entrySet()) {
			encoder.accept(bb, e.getKey());
			e.getValue().encode(bb);
		}
	}

	@Override
	public void decode(IByteBuffer bb) {
		clear();
		var decoder = meta.keyDecoder;
		for (int i = bb.ReadUIntPositive(); i > 0; i--) {
			K k = decoder.apply(bb);
			V v = meta.createValue();
			v.decode(bb);
			put(k, v);
		}
	}

	public <D extends Data> void putAllData(Map<K, D> dataMap) {
		Bean.toBeanMap(dataMap, this);
	}

	public <D extends Data> void toDataMap(Map<K, D> dataMap) {
		Bean.toDataMap(getMap(), dataMap);
	}

	public <D extends Data> HashMap<K, D> toDataMap() {
		var beanMap = getMap();
		var dataMap = new HashMap<K, D>(((beanMap.size() + 2) / 3) * 4);
		Bean.toDataMap(beanMap, dataMap);
		return dataMap;
	}

	@Override
	public TransactionLog createLog(ChangeCaptureMode mode) {
		return mode == ChangeCaptureMode.NONE ? new SortedMapTxnLog<>(this, map)
			: new TrackedBeanSortedMapTxnLog<>(this, map);
	}

	@Override
	public BeanChange createChange(@Nullable TransactionLog finalLog) {
		if (finalLog == null)
			return new SortedMap2Change<>(variableId(), this, map.comparator(), meta, null);
		//noinspection unchecked
		var delta = (TrackedBeanSortedMapTxnLog<K, V>)finalLog;
		return new SortedMap2Change<>(variableId(), this, map.comparator(), meta, delta.getModified());
	}
}
