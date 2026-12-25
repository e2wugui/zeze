package Zeze.Raft.RocksRaft;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper;

/**
 * 与 LogMap1 完全对应，只是继承自 LogSortedMap，value 使用 PSortedMap。
 */
public class LogSortedMap1<K extends Comparable<K>, V> extends LogSortedMap<K, V> {
	private static final long logTypeIdHead = Zeze.Transaction.Bean.hash64("Zeze.Raft.RocksRaft.LogSortedMap1<");

	protected final SerializeHelper.CodecFuncs<V> valueCodecFuncs;

	public LogSortedMap1(Class<K> keyClass, Class<V> valueClass) {
		this(Zeze.Transaction.Bean.hashLog(logTypeIdHead, keyClass, valueClass),
				SerializeHelper.createCodec(keyClass), SerializeHelper.createCodec(valueClass));
	}

	LogSortedMap1(int typeId, SerializeHelper.CodecFuncs<K> keyCodecFuncs, SerializeHelper.CodecFuncs<V> valueCodecFuncs) {
		super(typeId, keyCodecFuncs);
		this.valueCodecFuncs = valueCodecFuncs;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var keyEncoder = keyCodecFuncs.encoder;
		var valueEncoder = valueCodecFuncs.encoder;
		var modified = getModified();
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
		clearLiveValue();
		var modified = getModified();
		modified.clear();
		var keyDecoder = keyCodecFuncs.decoder;
		var valueDecoder = valueCodecFuncs.decoder;
		for (int i = bb.ReadUInt(); i > 0; --i)
			modified.put(keyDecoder.apply(bb), valueDecoder.apply(bb));

		for (int i = bb.ReadUInt(); i > 0; --i)
			modified.put(keyDecoder.apply(bb), null);
	}

	@Override
	public Log beginSavepoint() {
		var dup = new LogSortedMap1<>(getTypeId(), keyCodecFuncs, valueCodecFuncs);
		dup.setThis(getThis());
		dup.setBelong(getBelong());
		dup.setVariableId(getVariableId());
		dup.copyValueFrom(this);
		return dup;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" Modified:");
		ByteBuffer.BuildSortedString(sb, getModified());
		return sb.toString();
	}
}
