package Zeze.Transaction.Collections;

import java.util.Collections;
import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper.CodecFuncs;
import org.jspecify.annotations.Nullable;
import org.pcollections.PSet;

final class SetDeltaCodec {
	private SetDeltaCodec() {
	}

	static <V> void encode(ByteBuffer bb, CodecFuncs<V> codec, @Nullable Map<V, @Nullable Object> modified) {
		var encoder = codec.encoder;
		Map<V, @Nullable Object> m = modified != null ? modified : Collections.emptyMap();
		int addedCount = 0;
		for (var e : m.entrySet())
			if (e.getValue() != null)
				addedCount++;
		int last = 0;
		if (addedCount != 0) {
			last = bb.WriteTag(0, 1, IByteBuffer.LIST);
			bb.WriteListType(addedCount, codec.encodeType);
			for (var e : m.entrySet())
				if (e.getValue() != null)
					encoder.accept(bb, e.getKey());
		}
		if (addedCount != m.size()) {
			bb.WriteTag(last, 2, IByteBuffer.LIST);
			bb.WriteListType(m.size() - addedCount, codec.encodeType);
			for (var e : m.entrySet())
				if (e.getValue() == null)
					encoder.accept(bb, e.getKey());
		}
		bb.WriteByte(0);
	}

	static <V> PSet<V> apply(IByteBuffer bb, PSet<V> set, CodecFuncs<V> codec) {
		var tmp = set;
		int field = 0;
		for (int tag; (tag = bb.ReadByte()) != 0; ) {
			field = Delta.field(field, tag);
			if (field > 2)
				throw new IllegalStateException("unknown set delta field " + field);
			for (int n = Delta.listSize(bb, tag, codec.encodeType); n > 0; n--) {
				V value = codec.decoder.apply(bb);
				tmp = field == 1 ? tmp.plus(value) : tmp.minus(value);
			}
		}
		return tmp;
	}
}
