package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Objects;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper;
import Zeze.Util.Reflect;

/**
 * 与 {@link CollMap1} 完全对应，但底层使用 {@link org.pcollections.PSortedMap}，
 * 因此 key 必须实现 {@link Comparable}。事务模型与 CollMap1 一致。
 */
public class CollSortedMap1<K extends Comparable<K>, V> extends CollSortedMap<K, V> {
	protected final SerializeHelper.CodecFuncs<K> keyCodecFuncs;
	protected final SerializeHelper.CodecFuncs<V> valueCodecFuncs;
	private final int logTypeId;

	public CollSortedMap1(Class<K> keyClass, Class<V> valueClass) {
		this(0, keyClass, valueClass);
	}

	public CollSortedMap1(int variableId, Class<K> keyClass, Class<V> valueClass) {
		super(variableId);
		keyCodecFuncs = SerializeHelper.createCodec(keyClass);
		valueCodecFuncs = SerializeHelper.createCodec(valueClass);
		logTypeId = Zeze.Util.StableHash.hash32("Zeze.Raft.RocksRaft.LogSortedMap1<"
				+ Reflect.getStableName(keyClass) + ", " + Reflect.getStableName(valueClass) + '>');
	}

	private CollSortedMap1(int logTypeId, SerializeHelper.CodecFuncs<K> keyCodecFuncs,
						   SerializeHelper.CodecFuncs<V> valueCodecFuncs) {
		this.keyCodecFuncs = keyCodecFuncs;
		this.valueCodecFuncs = valueCodecFuncs;
		this.logTypeId = logTypeId;
	}

	@Override
	public void add(K key, V value) {
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (LogSortedMap1<K, V>)Transaction.requireCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			mapLog.add(key, value);
		} else
			map = map.plus(key, value);
	}

	@Override
	public void put(K key, V value) {
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (LogSortedMap1<K, V>)Transaction.requireCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			mapLog.put(key, value);
		} else
			map = map.plus(key, value);
	}

	@Override
	public void remove(K key) {
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (LogSortedMap1<K, V>)Transaction.requireCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			mapLog.remove(key);
		} else
			map = map.minus(key);
	}

	@Override
	public void clear() {
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (LogSortedMap1<K, V>)Transaction.requireCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			mapLog.clear();
		} else
			map = map.minusAll(map.keySet()); // 清空仍保留原比较器。
	}

	@Override
	public void followerApply(Log _log) {
		@SuppressWarnings("unchecked")
		var log = (LogSortedMap1<K, V>)_log;
		var modified = log.getModified();
		if (modified.isEmpty())
			return;
		HashMap<K, V> puts = null;
		ArrayList<K> removes = null;
		for (var e : modified.entrySet()) {
			if (e.getValue() != null) {
				if (puts == null)
					puts = new HashMap<>(modified.size() * 2);
				puts.put(e.getKey(), e.getValue());
			} else {
				if (removes == null)
					removes = new ArrayList<>(modified.size());
				removes.add(e.getKey());
			}
		}
		if (puts != null)
			map = map.plusAll(puts);
		if (removes != null)
			map = map.minusAll(removes);
	}

	@SuppressWarnings("unchecked")
	@Override
	public void leaderApplyNoRecursive(Log _log) {
		map = ((LogSortedMap1<K, V>)_log).getValue();
	}

	@Override
	public LogBean createLogBean() {
		var log = new LogSortedMap1<>(logTypeId, keyCodecFuncs, valueCodecFuncs);
		log.setBelong(parent());
		log.setThis(this);
		log.setVariableId(variableId());
		log.setValue(map);
		return log;
	}

	@Override
	protected void initChildrenRootInfo(Record.@Nullable RootInfo root) {
	}

	public void assign(CollSortedMap1<K, V> other) {
		if (this == other)
			return;
		var items = other.getMap();
		if (items.isEmpty()) {
			if (size() != 0)
				clear();
			return;
		}
		if (isManaged()) {
			//noinspection unchecked
			var mapLog = (LogSortedMap1<K, V>)Transaction.requireCurrent().logGetOrAdd(
					parent().objectId() + variableId(), this::createLogBean);
			if (!mapLog.getValue().isEmpty())
				mapLog.clear();
			mapLog.putAll(items);
		} else if (Objects.equals(map.comparator(), items.comparator())) {
			map = items;
		} else {
			var empty = map.minusAll(map.keySet());
			map = empty.plusAll(items);
		}
	}

	@Override
	public CollSortedMap1<K, V> copy() {
		var copy = new CollSortedMap1<>(logTypeId, keyCodecFuncs, valueCodecFuncs);
		copy.map = getMap();
		return copy;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var tmp = getMap();
		bb.WriteUInt(tmp.size());
		var keyEncoder = keyCodecFuncs.encoder;
		var valueEncoder = valueCodecFuncs.encoder;
		for (var e : tmp.entrySet()) {
			keyEncoder.accept(bb, e.getKey());
			valueEncoder.accept(bb, e.getValue());
		}
	}

	@Override
	public void decode(IByteBuffer bb) {
		clear();
		var keyDecoder = keyCodecFuncs.decoder;
		var valueDecoder = valueCodecFuncs.decoder;
		for (int i = bb.ReadUInt(); i > 0; i--) {
			var key = keyDecoder.apply(bb);
			var value = valueDecoder.apply(bb);
			put(key, value);
		}
	}
}
