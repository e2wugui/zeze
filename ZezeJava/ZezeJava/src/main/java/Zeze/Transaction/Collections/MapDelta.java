package Zeze.Transaction.Collections;

import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper.CodecFuncs;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Record.RootInfo;
import org.jspecify.annotations.Nullable;
import org.pcollections.PMap;

/** Map 与 SortedMap 共用线格式。始终在原持久化映射上增删，保留有序映射的比较器和等价键语义。 */
final class MapDelta {
	private MapDelta() {
	}

	static <K, V> void encodeValues(ByteBuffer bb, Meta2<K, V> meta, CodecFuncs<V> codec,
									@Nullable Map<K, @Nullable V> modified) {
		if (modified != null) {
			int replaced = 0;
			for (var value : modified.values())
				if (value != null)
					replaced++;
			int last = 0;
			if (replaced != 0) {
				last = bb.WriteTag(0, 1, IByteBuffer.MAP);
				bb.WriteMapType(replaced, meta.keyEncodeType, codec.encodeType);
				for (var e : modified.entrySet()) {
					var value = e.getValue();
					if (value != null) {
						meta.keyEncoder.accept(bb, e.getKey());
						codec.encoder.accept(bb, value);
					}
				}
			}
			if (replaced != modified.size()) {
				bb.WriteTag(last, 2, IByteBuffer.LIST);
				bb.WriteListType(modified.size() - replaced, meta.keyEncodeType);
				for (var e : modified.entrySet())
					if (e.getValue() == null)
						meta.keyEncoder.accept(bb, e.getKey());
			}
		}
		bb.WriteByte(0);
	}

	static <K, V> PMap<K, V> applyValues(IByteBuffer bb, PMap<K, V> map, Meta2<K, V> meta, CodecFuncs<V> codec) {
		int field = 0;
		for (int tag; (tag = bb.ReadByte()) != 0; ) {
			field = Delta.field(field, tag);
			switch (field) {
			case 1:
				for (int n = Delta.mapSize(bb, tag, meta.keyEncodeType, codec.encodeType); n > 0; n--)
					map = map.plus(meta.keyDecoder.apply(bb), codec.decoder.apply(bb));
				break;
			case 2:
				for (int n = Delta.listSize(bb, tag, meta.keyEncodeType); n > 0; n--)
					map = map.minus(meta.keyDecoder.apply(bb));
				break;
			default:
				throw new IllegalStateException("unknown map delta field " + field);
			}
		}
		return map;
	}

	static <K, V extends Bean> PMap<K, V> applyBeans(IByteBuffer bb, PMap<K, V> map, BeanValueMapMeta<K, V> meta,
													Bean owner, @Nullable RootInfo root) {
		int field = 0;
		for (int tag; (tag = bb.ReadByte()) != 0; ) {
			field = Delta.field(field, tag);
			switch (field) {
			case 1:
				for (int n = Delta.listSize(bb, tag, meta.keyEncodeType); n > 0; n--)
					map = map.minus(meta.keyDecoder.apply(bb));
				break;
			case 2:
				for (int n = Delta.mapSize(bb, tag, meta.keyEncodeType, meta.valueEncodeType); n > 0; n--) {
					K key = meta.keyDecoder.apply(bb);
					V value = meta.createValue();
					value.decode(bb);
					value.initRootInfo(root, owner);
					value.mapKey(key);
					map = map.plus(key, value);
				}
				break;
			case 3:
				for (int n = Delta.mapSize(bb, tag, meta.keyEncodeType, IByteBuffer.BEAN); n > 0; n--) {
					K key = meta.keyDecoder.apply(bb);
					V value = map.get(key);
					if (value == null)
						throw new IllegalStateException("missing key for in-place map delta: " + key);
					value.applyDelta(bb);
				}
				break;
			default:
				throw new IllegalStateException("unknown map delta field " + field);
			}
		}
		return map;
	}
}
