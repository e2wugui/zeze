package Zeze.Transaction.Collections;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PSet1 的变更日志载荷：借用最终增量集合用于监听与同步编码。 */
public class LogSet1<V> extends LogBean {
	/** 加入项的哑值：非 null（PRESENT）表示加入，null 表示删除。 */
	public static final Object PRESENT = new Object();

	protected final Set1Meta<V> meta;
	private @Nullable HashMap<V, @Nullable Object> modified;

	public LogSet1(int varId, @Nullable Bean source, Set1Meta<V> meta, @Nullable HashMap<V, @Nullable Object> modified) {
		super(varId, source);
		this.meta = meta;
		this.modified = modified;
	}

	public final HashMap<V, @Nullable Object> getModified() {
		return modified != null ? modified : (modified = new HashMap<>());
	}

	@Override
	public void encode(ByteBuffer bb) {
		var encoder = meta.valueCodec.encoder;
		Map<V, @Nullable Object> m = modified != null ? modified : Collections.emptyMap();
		int addedCount = 0;
		for (var e : m.entrySet())
			if (e.getValue() != null)
				addedCount++;
		int last = 0;
		if (addedCount != 0) {
			last = bb.WriteTag(0, 1, IByteBuffer.LIST);
			bb.WriteListType(addedCount, meta.valueCodec.encodeType);
			for (var e : m.entrySet())
				if (e.getValue() != null)
					encoder.accept(bb, e.getKey());
		}
		if (addedCount != m.size()) {
			bb.WriteTag(last, 2, IByteBuffer.LIST);
			bb.WriteListType(m.size() - addedCount, meta.valueCodec.encodeType);
			for (var e : m.entrySet())
				if (e.getValue() == null)
					encoder.accept(bb, e.getKey());
		}
		bb.WriteByte(0);
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" modified:");
		ByteBuffer.BuildSortedString(sb, modified);
		return sb.toString();
	}
}
