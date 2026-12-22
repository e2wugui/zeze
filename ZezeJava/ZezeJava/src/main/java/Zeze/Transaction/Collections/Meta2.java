package Zeze.Transaction.Collections;

import java.util.function.BiConsumer;
import java.util.function.Function;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper;

/**
 * 键值集合的公共元数据，保存键值类型和键编解码器。
 * <ul>
 *   <li>{@link Map1Meta} 和 {@link SortedMap1Meta} 提供非 Bean 值的编解码。</li>
 *   <li>{@link Map2Meta} 和 {@link SortedMap2Meta} 通过 {@link BeanValueMapMeta} 共用 Bean 构造工厂和编码类型。</li>
 *   <li>GTable 外层的值是行 Bean，因此使用 {@link Map2Meta}。行内按单元格的值类型选 Map1 或 Map2。</li>
 * </ul>
 */
public sealed abstract class Meta2<K, V> permits Map1Meta, SortedMap1Meta, BeanValueMapMeta {
	public final Class<?> keyClass;
	public final Class<?> valueClass;
	public final int keyEncodeType;
	public final BiConsumer<ByteBuffer, K> keyEncoder;
	public final Function<IByteBuffer, K> keyDecoder;
	public final SerializeHelper.ObjectIntFunction<IByteBuffer, K> keyDecoderWithType;

	Meta2(Class<K> keyClass, Class<?> valueClass) {
		this.keyClass = keyClass;
		this.valueClass = valueClass;
		var keyCodec = SerializeHelper.createCodec(keyClass);
		keyEncodeType = keyCodec.encodeType;
		keyEncoder = keyCodec.encoder;
		keyDecoder = keyCodec.decoder;
		keyDecoderWithType = keyCodec.decoderWithType;
	}
}
