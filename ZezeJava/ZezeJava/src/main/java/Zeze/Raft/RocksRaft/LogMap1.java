package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper;

/**
 * 基础类型 Map 容器的增量日志：单容器 modified 记键差量，value 非 null 为 put、null 为 remove。
 */
public class LogMap1<K, V> extends LogMap<K, V> {
	private static final long logTypeIdHead = Zeze.Transaction.Bean.hash64("Zeze.Raft.RocksRaft.LogMap1<");

	protected final SerializeHelper.CodecFuncs<K> keyCodecFuncs;
	protected final SerializeHelper.@Nullable CodecFuncs<V> valueCodecFuncs;

	private final HashMap<K, @Nullable V> modified = new HashMap<>();

	public LogMap1(Class<K> keyClass, Class<V> valueClass) {
		this(Zeze.Transaction.Bean.hashLog(logTypeIdHead, keyClass, valueClass), keyClass, valueClass);
	}

	LogMap1(int typeId, Class<K> keyClass, Class<V> valueClass) {
		super(typeId);
		keyCodecFuncs = SerializeHelper.createCodec(keyClass);
		valueCodecFuncs = SerializeHelper.createCodec(valueClass);
	}

	LogMap1(int typeId, SerializeHelper.CodecFuncs<K> keyCodecFuncs, SerializeHelper.@Nullable CodecFuncs<V> valueCodecFuncs) {
		super(typeId);
		this.keyCodecFuncs = keyCodecFuncs;
		this.valueCodecFuncs = valueCodecFuncs;
	}

	public final HashMap<K, @Nullable V> getModified() {
		return modified;
	}

	private SerializeHelper.CodecFuncs<V> requireValueCodecFuncs() {
		var codec = valueCodecFuncs;
		if (codec == null)
			throw new IllegalStateException("LogMap1 valueCodecFuncs is not initialized");
		return codec;
	}

	public final @Nullable V get(K key) {
		return requireValue().get(key);
	}

	public final void add(K key, V value) {
		put(key, value);
	}

	public final void put(K key, V value) {
		setValue(requireValue().plus(key, value));
		modified.put(key, value);
	}

	public final void putAll(Map<? extends K, ? extends V> items) {
		if (items.isEmpty())
			return;
		setValue(requireValue().plusAll(items));
		items.forEach(modified::put);
	}

	public final void remove(K key) {
		setValue(requireValue().minus(key));
		modified.put(key, null);
	}

	public final void clear() {
		requireValue().forEach((k, v) -> modified.put(k, null));
		setValue(Zeze.Collections.Persistents.map());
	}

	@Override
	public void encode(ByteBuffer bb) {
		var keyEncoder = keyCodecFuncs.encoder;
		var valueEncoder = requireValueCodecFuncs().encoder;
		// 按 put / remove 两段分别带长度前缀编码，保持既有线格式。
		int puttedCount = 0;
		for (var e : modified.entrySet())
			if (e.getValue() != null)
				puttedCount++;
		bb.WriteUInt(puttedCount);
		for (var e : modified.entrySet()) {
			var v = e.getValue();
			if (v != null) {
				keyEncoder.accept(bb, e.getKey());
				valueEncoder.accept(bb, v);
			}
		}

		bb.WriteUInt(modified.size() - puttedCount);
		for (var e : modified.entrySet())
			if (e.getValue() == null)
				keyEncoder.accept(bb, e.getKey());
	}

	@Override
	public void decode(IByteBuffer bb) {
		modified.clear();
		var keyDecoder = keyCodecFuncs.decoder;
		var valueDecoder = requireValueCodecFuncs().decoder;
		for (int i = bb.ReadUInt(); i > 0; --i)
			modified.put(keyDecoder.apply(bb), valueDecoder.apply(bb));

		for (int i = bb.ReadUInt(); i > 0; --i)
			modified.put(keyDecoder.apply(bb), null);
	}

	@Override
	public void endSavepoint(Savepoint currentSp) {
		var log = currentSp.getLog(getLogKey());
		if (log != null) {
			@SuppressWarnings("unchecked")
			var currentLog = (LogMap1<K, V>)log;
			currentLog.setValue(this.getValue());
			currentLog.mergeChangeNote(this);
		} else
			currentSp.putLog(this);
	}

	private void mergeChangeNote(LogMap1<K, V> another) {
		modified.putAll(another.modified);
	}

	@Override
	public Log beginSavepoint() {
		var dup = new LogMap1<>(getTypeId(), keyCodecFuncs, valueCodecFuncs);
		dup.setThis(getThis());
		dup.setBelong(getBelong());
		dup.setVariableId(getVariableId());
		dup.setValue(getValue());
		return dup;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" Modified:");
		ByteBuffer.BuildSortedString(sb, modified);
		return sb.toString();
	}
}
