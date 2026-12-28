package Zeze.Transaction.Collections;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.ChangeCaptureMode;

import org.jspecify.annotations.Nullable;
import Zeze.Collections.Persistents;

/** 事务 Map（1系）：不可变键值按值拷贝记账，不支持 Bean 值。 */
public class PMap1<K, V> extends PMap<K, V> {
	protected final Map1Meta<K, V> meta;

	public PMap1(Class<K> keyClass, Class<V> valueClass) {
		this(0, Map1Meta.get(keyClass, valueClass));
	}

	public PMap1(Map1Meta<K, V> meta) {
		this(0, meta);
	}

	public PMap1(int variableId, Map1Meta<K, V> meta) {
		super(variableId);
		this.meta = meta;
	}

	public Map1Meta<K, V> getMeta() {
		return meta;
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
			var mapLog = (MapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			return mapLog.put(key, value);
		}
		var exist = map.get(key);
		map = map.plus(key, value);
		return exist;
	}

	/** 操作期间输入内容须保持稳定。若视图会随目标写入而变化，调用方须先复制，否则可能遗漏事务增量。 */
	@Override
	public void putAll(Map<? extends K, ? extends V> m) {
		if (m.isEmpty())
			return;
		if (m instanceof PMap1)
			m = ((PMap1<? extends K, ? extends V>)m).getMap(); // 捕获不可变快照
		m.forEach((k, v) -> {
			if (k == null)
				throw new IllegalArgumentException("null key");
			if (v == null)
				throw new IllegalArgumentException("null value");
		});

		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (MapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			mapLog.putAll(m);
		} else
			map = map.plusAll(m);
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
		map = MapDeltaCodec.applyValues(bb, map, meta, meta.valueCodec);
	}

	private void assignSnapshot(org.pcollections.PMap<K, V> items) {
		if (items.isEmpty()) {
			clear();
			return;
		}
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (MapTxnLog<K, V>)Transaction.getCurrentVerifyWrite(this).logGetOrAdd(this);
			if (!mapLog.getValue().isEmpty())
				mapLog.clear();
			mapLog.putAll(items);
		} else
			map = items;
	}

	public void assign(PMap1<K, V> pmap) {
		if (this == pmap)
			return;
		assignSnapshot(pmap.getMap());
	}

	/** 原子替换内容：先校验整批输入再写入，避免失败清空原值及受管态双重日志查找。 */
	public void assignData(Map<? extends K, ? extends V> dataMap) {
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
		assignSnapshot(Persistents.<K, V>map().plusAll(dataMap));
	}

	/** 通过单趟 builder 构造快照并原子替换，供 IntHashMap/LongHashMap 等特化容器复用。 */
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
		});
		assignSnapshot(copied);
	}

	@Override
	public PMap1<K, V> copy() {
		var copy = new PMap1<>(meta);
		copy.map = getMap();
		return copy;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var tmp = getMap();
		bb.WriteUInt(tmp.size());
		var keyEncoder = meta.keyEncoder;
		var valueEncoder = meta.valueCodec.encoder;
		tmp.forEach((k, v) -> {
			keyEncoder.accept(bb, k);
			valueEncoder.accept(bb, v);
		});
	}

	@Override
	public void decode(IByteBuffer bb) {
		clear();
		var keyDecoder = meta.keyDecoder;
		var valueDecoder = meta.valueCodec.decoder;
		int n = bb.ReadUIntPositive();
		if (n == 0)
			return;
		// 暂存后一次性批量写入，与逐条 put 语义等价（同键后写覆盖）。
		var m = new HashMap<K, V>(((initialDecodeCapacity(n) + 2) / 3) * 4);
		for (int i = n; i > 0; i--) {
			m.put(keyDecoder.apply(bb), valueDecoder.apply(bb));
		}
		putAll(m);
	}

	@Override
	public TransactionLog createLog(ChangeCaptureMode mode) {
		return mode == ChangeCaptureMode.NONE ? new MapTxnLog<>(this, map)
			: new TrackedMapTxnLog<>(this, map);
	}

	@Override
	public BeanChange createChange(@Nullable TransactionLog finalLog) {
		if (finalLog == null)
			return new Map1Change<>(variableId(), this, meta, null);
		//noinspection unchecked
		var delta = (TrackedMapTxnLog<K, V>)finalLog;
		return new Map1Change<>(variableId(), this, meta, delta.getModified());
	}
}
