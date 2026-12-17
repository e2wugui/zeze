package Zeze.Transaction.Collections;

import java.util.Collections;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PSortedMap1 变更日志载荷：用于同进程监听与增量编码。 */
public class LogSortedMap1<K extends Comparable<K>, V> extends LogBean {
	protected final SortedMap1Meta<K, V> meta;
	private final @Nullable Comparator<? super K> comparator;
	/** 结构增量：value 非 null 为替换项，null 为删除标记；沿用源比较器折叠等价键。 */
	private @Nullable Map<K, @Nullable V> modified;

	public LogSortedMap1(int varId, @Nullable Bean source, @Nullable Comparator<? super K> comparator,
						 SortedMap1Meta<K, V> meta, @Nullable Map<K, @Nullable V> modified) {
		super(varId, source);
		this.meta = meta;
		this.comparator = comparator;
		this.modified = modified;
	}

	@Override
	public int wireType() {
		return IByteBuffer.BYTES;
	}

	@Override
	public boolean isFramedDelta() {
		return true;
	}

	public final Map<K, @Nullable V> getModified() {
		return modified != null ? modified : (modified = new TreeMap<>(comparator));
	}

	@Override
	public void encode(ByteBuffer bb) {
		Map<K, @Nullable V> m = modified != null ? modified : Collections.emptyMap();
		var keyEncoder = meta.keyEncoder;
		var valueEncoder = meta.valueCodec.encoder;
		int replacedCount = 0;
		for (var e : m.entrySet())
			if (e.getValue() != null)
				replacedCount++;
		bb.WriteUInt(replacedCount);
		for (var e : m.entrySet()) {
			var v = e.getValue();
			if (v != null) {
				keyEncoder.accept(bb, e.getKey());
				valueEncoder.accept(bb, v);
			}
		}

		bb.WriteUInt(m.size() - replacedCount);
		for (var e : m.entrySet())
			if (e.getValue() == null)
				keyEncoder.accept(bb, e.getKey());
	}
}
