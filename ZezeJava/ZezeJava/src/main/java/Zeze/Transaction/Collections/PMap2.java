package Zeze.Transaction.Collections;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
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
import Zeze.Collections.Persistents;

/**
 * 事务 Map（2系）：Bean 值受管，原位修改同样记账。
 * 未受管 Map 可暂存受管值的引用；值仍归原容器所有，不能随临时 Map 再次挂接受管。
 */
public class PMap2<K, V extends Bean> extends PMap<K, V> {
	protected final Map2Meta<K, V> meta;

	public PMap2(Class<K> keyClass, Class<V> valueClass) {
		meta = Map2Meta.get(keyClass, valueClass);
	}

	public PMap2(Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor) {
		meta = Map2Meta.create(keyClass, valueClass, valueCtor);
	}

	public PMap2(Map2Meta<K, V> meta) {
		this.meta = meta;
	}

	public Map2Meta<K, V> getMeta() {
		return meta;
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
		meta.checkValue(value);

		if (isManaged()) {
			// 先取写权限再挂接，避免拒绝路径污染输入 Bean 归属。
			//noinspection unchecked
			var mapLog = (MapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			value.initRootInfoWithRedo(rootInfo, this);
			value.mapKey(key);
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
		if (m instanceof PMap2)
			m = ((PMap2<? extends K, ? extends V>)m).getMap(); // 捕获不可变快照
		else
			m = new LinkedHashMap<>(m); // 按输入顺序固定惰性视图的键值引用，供挂接、写入和增量记录共用。

		// 整批通过校验后再写 mapKey 或挂接 Bean。已受管项由 initRootInfoWithRedo 拒绝并中止事务。
		m.forEach((k, value) -> {
			if (k == null)
				throw new IllegalArgumentException("null key");
			if (value == null)
				throw new IllegalArgumentException("null value");
			meta.checkValue(value);
		});
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (MapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			m.forEach((k, v) -> {
				v.initRootInfoWithRedo(rootInfo, this);
				v.mapKey(k);
			});
			mapLog.putAll(m);
		} else {
			m.forEach((k, v) -> {
				if (!v.isManaged())
					v.mapKey(k);
			});
			map = map.plusAll(m);
		}
	}

	@Override
	public @Nullable V remove(Object key) {
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (MapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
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
			var mapLog = (MapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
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
			var mapLog = (MapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			mapLog.clear();
		} else
			map = Persistents.map();
	}

	@Override
	protected void applyDeltaImpl(IByteBuffer bb) {
		map = MapDeltaCodec.applyBeans(bb, map, meta, this, rootInfo);
	}

	@Override
	protected void initChildrenRootInfo(Record.RootInfo root) {
		if (map.isEmpty())
			return;
		map.forEach((k, value) -> {
			value.initRootInfo(root, this);
			// 挂接前可能经过多个未受管容器，定位键以最终取得所有权的容器为准。
			value.mapKey(k);
		});
	}

	@Override
	protected void initChildrenRootInfoWithRedo(Record.RootInfo root) {
		if (map.isEmpty())
			return;
		map.forEach((k, value) -> {
			value.initRootInfoWithRedo(root, this);
			value.mapKey(k);
		});
	}

	@SuppressWarnings("unchecked")
	private static <K, V extends Bean> V copyEntryNoValidate(K k, V v) {
		var value = (V)v.copy();
		// mapKey 属瞬态容器定位信息，不由 Bean.copy 复制，须重新绑定。
		value.mapKey(k);
		return value;
	}

	@SuppressWarnings("unchecked")
	private static <K, V extends Bean> org.pcollections.PMap<K, V> copyEntries(
			org.pcollections.PMap<K, V> source, Map2Meta<K, V> targetMeta) {
		if (!targetMeta.hasValueValidator())
			return Persistents.mapMapValues(source, PMap2::copyEntryNoValidate);
		return Persistents.mapMapValues(source, (k, v) -> {
			var value = (V)v.copy();
			targetMeta.checkValue(value);
			value.mapKey(k);
			return value;
		});
	}

	private void assignCopied(org.pcollections.PMap<K, V> copied) {
		if (copied.isEmpty()) {
			clear();
			return;
		}
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (MapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			copied.forEach((k, v) -> v.initRootInfoWithRedo(rootInfo, this));
			if (!mapLog.getValue().isEmpty())
				mapLog.clear();
			mapLog.putAll(copied);
		} else
			map = copied;
	}

	@Override
	public PMap2<K, V> copy() {
		return copy(meta);
	}

	private PMap2<K, V> copy(Map2Meta<K, V> targetMeta) {
		// 深拷贝值，避免副本继续引用原记录的受管 Bean。
		var copy = new PMap2<>(targetMeta);
		copy.map = copyEntries(getMap(), targetMeta);
		return copy;
	}

	/** 深拷贝元素赋值：2 系值可变，避免两个容器共享同一 Bean 引用。 */
	public void assign(PMap2<K, V> pmap) {
		if (this == pmap)
			return; // 避免自赋值先 clear 导致原内容丢失
		// 使用目标映射校验和复制，成功后才清空。
		assignCopied(copyEntries(pmap.getMap(), meta));
	}

	/** 从 Data 映射单趟构造元素并整体替换，避免逐条 put 与 SimpleImmutableEntry 分配。 */
	public <D extends Data> void assignData(Map<K, D> dataMap) {
		if (dataMap.isEmpty()) {
			clear();
			return;
		}
		var copied = Persistents.mapMap(dataMap, (k, d) -> {
			if (k == null)
				throw new IllegalArgumentException("null key");
			if (d == null)
				throw new IllegalArgumentException("null value");
			var v = createValue();
			v.assign(d);
			meta.checkValue(v);
			v.mapKey(k);
			return v;
		});
		assignCopied(copied);
	}

	/** 通过单趟 builder 构造元素映射并整体替换，供 IntHashMap/LongHashMap 等特化容器复用。 */
	public void assignData(int sizeHint, Consumer<Map<K, V>> filler) {
		if (sizeHint == 0) {
			clear();
			return;
		}
		var copied = Persistents.buildMap(sizeHint, filler);
		copied.forEach((k, v) -> {
			if (k == null)
				throw new IllegalArgumentException("null key");
			if (v == null)
				throw new IllegalArgumentException("null value");
			meta.checkValue(v);
			if (!v.isManaged())
				v.mapKey(k);
		});
		assignCopied(copied);
	}

	@Override
	public void encode(ByteBuffer bb) {
		var tmp = getMap();
		bb.WriteUInt(tmp.size());
		var encoder = meta.keyEncoder;
		tmp.forEach((k, v) -> {
			encoder.accept(bb, k);
			v.encode(bb);
		});
	}

	@Override
	public void decode(IByteBuffer bb) {
		clear();
		var decoder = meta.keyDecoder;
		int n = bb.ReadUIntPositive();
		if (n == 0)
			return;
		// 暂存后一次性批量写入。
		var m = new HashMap<K, V>(((initialDecodeCapacity(n) + 2) / 3) * 4);
		for (int i = n; i > 0; i--) {
			K k = decoder.apply(bb);
			V v = meta.createValue();
			v.decode(bb);
			m.put(k, v);
		}
		putAll(m);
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
		return mode == ChangeCaptureMode.NONE ? new MapTxnLog<>(this, map)
			: new TrackedBeanMapTxnLog<>(this, map);
	}

	@Override
	public BeanChange createChange(@Nullable TransactionLog finalLog) {
		if (finalLog == null)
			return new Map2Change<>(variableId(), this, meta, null);
		//noinspection unchecked
		var delta = (TrackedBeanMapTxnLog<K, V>)finalLog;
		return new Map2Change<>(variableId(), this, meta, delta.getModified());
	}
}
