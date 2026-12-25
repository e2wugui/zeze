package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.TreeMap;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper;
import org.pcollections.Empty;
import org.pcollections.TreePMap;

/**
 * 与 LogMap1 完全对应，只是继承自 LogSortedMap，value 使用 PSortedMap。
 */
public class LogSortedMap1<K extends Comparable<K>, V> extends LogSortedMap<K, V> {
	private static final long logTypeIdHead = Zeze.Transaction.Bean.hash64("Zeze.Raft.RocksRaft.LogSortedMap1<");

	protected final SerializeHelper.CodecFuncs<K> keyCodecFuncs;
	protected final SerializeHelper.@Nullable CodecFuncs<V> valueCodecFuncs;

	/** 结构增量按自然键序合并等价键。 */
	private final Map<K, @Nullable V> modified = new TreeMap<>();

	public LogSortedMap1(Class<K> keyClass, Class<V> valueClass) {
		this(Zeze.Transaction.Bean.hashLog(logTypeIdHead, keyClass, valueClass), keyClass, valueClass);
	}

	LogSortedMap1(int typeId, Class<K> keyClass, Class<V> valueClass) {
		this(typeId, SerializeHelper.createCodec(keyClass), SerializeHelper.createCodec(valueClass));
	}

	LogSortedMap1(int typeId, SerializeHelper.CodecFuncs<K> keyCodecFuncs, SerializeHelper.@Nullable CodecFuncs<V> valueCodecFuncs) {
		super(typeId);
		this.keyCodecFuncs = keyCodecFuncs;
		this.valueCodecFuncs = valueCodecFuncs;
	}

	public final Map<K, @Nullable V> getModified() {
		return modified;
	}

	private SerializeHelper.CodecFuncs<V> requireValueCodecFuncs() {
		var codec = valueCodecFuncs;
		if (codec == null)
			throw new IllegalStateException("LogSortedMap1 valueCodecFuncs is not initialized");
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
		var cur = requireValue();
		if (cur.isEmpty())
			return;
		cur.forEach((k, v) -> modified.put(k, null));
		var comp = cur.comparator();
		setValue(comp != null ? TreePMap.empty(comp) : Empty.sortedMap());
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
			var currentLog = (LogSortedMap1<K, V>)log;
			currentLog.setValue(this.getValue());
			currentLog.mergeChangeNote(this);
		} else
			currentSp.putLog(this);
	}

	private void mergeChangeNote(LogSortedMap1<K, V> another) {
		modified.putAll(another.modified);
	}

	@Override
	public Log beginSavepoint() {
		var dup = new LogSortedMap1<>(getTypeId(), keyCodecFuncs, valueCodecFuncs);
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
