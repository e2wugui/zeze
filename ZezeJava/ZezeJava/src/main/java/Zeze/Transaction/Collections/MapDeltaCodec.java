package Zeze.Transaction.Collections;

import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper.CodecFuncs;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Record.RootInfo;
import org.jspecify.annotations.Nullable;
import org.pcollections.PMap;

/** 四种 Map 共用线格式。始终在原持久化映射上增删，保留有序映射的比较器和等价键语义。 */
final class MapDeltaCodec {
	private static final int REMOVED = 1;
	private static final int REPLACED = 2;
	private static final int CHANGED = 3; // 仅 Map2 和 SortedMap2

	private MapDeltaCodec() {
	}

	static <K, V> void forEachModified(@Nullable Map<K, @Nullable V> modified,
			BiConsumer<? super K, ? super V> upsert, Consumer<? super K> remove) {
		if (modified != null) {
			modified.forEach((key, value) -> {
				if (value != null)
					upsert.accept(key, value);
				else
					remove.accept(key);
			});
		}
	}

	static <K, V> void encodeValues(ByteBuffer bb, Meta2<K, V> meta, CodecFuncs<V> codec,
									@Nullable Map<K, @Nullable V> modified) {
		encodeModified(bb, meta, codec.encodeType, codec.encoder, modified);
		bb.WriteByte(0);
	}

	static <K, V extends Bean> void encodeBeans(ByteBuffer bb, BeanValueMapMeta<K, V> meta,
			Map<K, @Nullable V> modified, Map<K, BeanChange> edits) {
		int last = encodeModified(bb, meta, meta.valueEncodeType, (out, value) -> value.encode(out), modified);
		if (!edits.isEmpty()) {
			bb.WriteTag(last, CHANGED, IByteBuffer.MAP);
			bb.WriteMapType(edits.size(), meta.keyEncodeType, IByteBuffer.BEAN);
			for (var e : edits.entrySet()) {
				meta.keyEncoder.accept(bb, e.getKey());
				e.getValue().encode(bb);
			}
		}
		bb.WriteByte(0);
	}

	// 返回最后写入的字段号，供 Map2 继续写原位编辑。
	private static <K, V> int encodeModified(ByteBuffer bb, Meta2<K, V> meta, int valueType,
			BiConsumer<ByteBuffer, V> encoder, @Nullable Map<K, @Nullable V> modified) {
		if (modified == null || modified.isEmpty())
			return 0;

		int removed = 0;
		for (var value : modified.values())
			if (value == null)
				removed++;

		int last = 0;
		if (removed != 0) {
			last = bb.WriteTag(last, REMOVED, IByteBuffer.LIST);
			bb.WriteListType(removed, meta.keyEncodeType);
			for (var e : modified.entrySet())
				if (e.getValue() == null)
					meta.keyEncoder.accept(bb, e.getKey());
		}

		int replaced = modified.size() - removed;
		if (replaced != 0) {
			last = bb.WriteTag(last, REPLACED, IByteBuffer.MAP);
			bb.WriteMapType(replaced, meta.keyEncodeType, valueType);
			for (var e : modified.entrySet()) {
				var value = e.getValue();
				if (value != null) {
					meta.keyEncoder.accept(bb, e.getKey());
					encoder.accept(bb, value);
				}
			}
		}
		return last;
	}

	static <K, V> PMap<K, V> applyValues(IByteBuffer bb, PMap<K, V> map, Meta2<K, V> meta, CodecFuncs<V> codec) {
		return apply(bb, map, meta, codec.encodeType, (in, key) -> codec.decoder.apply(in), null);
	}

	static <K, V extends Bean> PMap<K, V> applyBeans(IByteBuffer bb, PMap<K, V> map, BeanValueMapMeta<K, V> meta,
													Bean owner, @Nullable RootInfo root) {
		return apply(bb, map, meta, meta.valueEncodeType, (in, key) -> {
			V value = meta.createValue();
			value.decode(in);
			value.initRootInfo(root, owner);
			value.mapKey(key);
			return value;
		}, Bean::applyDelta);
	}

	private static <K, V> PMap<K, V> apply(IByteBuffer bb, PMap<K, V> map, Meta2<K, V> meta, int valueType,
			BiFunction<IByteBuffer, K, V> readValue, @Nullable BiConsumer<V, IByteBuffer> edit) {
		int field = 0;
		for (int tag; (tag = bb.ReadByte()) != 0; ) {
			field = Delta.field(field, tag);
			switch (field) {
			case REMOVED:
				for (int n = Delta.listSize(bb, tag, meta.keyEncodeType); n > 0; n--)
					map = map.minus(meta.keyDecoder.apply(bb));
				break;
			case REPLACED:
				for (int n = Delta.mapSize(bb, tag, meta.keyEncodeType, valueType); n > 0; n--) {
					K key = meta.keyDecoder.apply(bb);
					map = map.plus(key, readValue.apply(bb, key));
				}
				break;
			case CHANGED:
				if (edit == null)
					throw new IllegalStateException("unexpected in-place edit for value map");
				for (int n = Delta.mapSize(bb, tag, meta.keyEncodeType, IByteBuffer.BEAN); n > 0; n--) {
					K key = meta.keyDecoder.apply(bb);
					V value = map.get(key);
					if (value == null)
						throw new IllegalStateException("missing key for in-place map delta: " + key);
					edit.accept(value, bb);
				}
				break;
			default:
				throw new IllegalStateException("unknown map delta field " + field);
			}
		}
		return map;
	}
}
