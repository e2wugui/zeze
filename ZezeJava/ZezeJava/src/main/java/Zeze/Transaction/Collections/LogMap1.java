package Zeze.Transaction.Collections;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PMap1 变更日志载荷：用于同进程监听与增量编码。 */
public class LogMap1<K, V> extends LogBean {
	protected final Map1Meta<K, V> meta;
	/** 结构增量：value 非 null 为替换项，null 为删除标记。 */
	private @Nullable HashMap<K, @Nullable V> modified;

	public LogMap1(int varId, @Nullable Bean source, Map1Meta<K, V> meta, @Nullable HashMap<K, @Nullable V> modified) {
		super(varId, source);
		this.meta = meta;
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

	public final HashMap<K, @Nullable V> getModified() {
		return modified != null ? modified : (modified = new HashMap<>());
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
