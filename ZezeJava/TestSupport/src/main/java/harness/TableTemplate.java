package harness;

import java.sql.ResultSet;
import java.util.function.Function;
import java.util.function.Supplier;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.SQLStatement;
import Zeze.Transaction.Bean;
import Zeze.Transaction.TableX;
import Zeze.Util.StableHash;

/** Unregistered template for tests with custom codecs and no generated table. */
public final class TableTemplate<K extends Comparable<K>, V extends Bean> extends TableX<K, V> {
	private final Class<K> keyClass;
	private final Class<? extends V> valueClass;
	private final Function<K, ByteBuffer> encode;
	private final Function<ByteBuffer, K> decode;
	private final Supplier<? extends V> factory;

	public TableTemplate(String name, Class<K> keyClass, Class<? extends V> valueClass,
						 Function<K, ByteBuffer> encode, Function<ByteBuffer, K> decode, Supplier<? extends V> factory) {
		super(StableHash.hash32(name), name);
		this.keyClass = keyClass;
		this.valueClass = valueClass;
		this.encode = encode;
		this.decode = decode;
		this.factory = factory;
	}

	public static <V extends Bean> TableTemplate<Long, V> longKey(
			String name, Class<? extends V> type, Supplier<? extends V> factory) {
		return new TableTemplate<>(name, Long.class, type, key -> {
			var bb = ByteBuffer.Allocate(9);
			bb.WriteLong(key);
			return bb;
		}, ByteBuffer::ReadLong, factory);
	}

	@Override
	public Class<K> getKeyClass() {
		return keyClass;
	}

	@Override
	public Class<? extends V> getValueClass() {
		return valueClass;
	}

	@Override
	public ByteBuffer encodeKey(K key) {
		return encode.apply(key);
	}

	@Override
	public K decodeKey(ByteBuffer bb) {
		return decode.apply(bb);
	}

	@Override
	public V newValue() {
		return factory.get();
	}

	@Override
	public K decodeKeyResultSet(ResultSet rs) {
		throw new UnsupportedOperationException();
	}

	@Override
	public void encodeKeySQLStatement(SQLStatement st, K key) {
		throw new UnsupportedOperationException();
	}
}
