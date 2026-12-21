package Zeze.Transaction.Collections;

import java.util.HashMap;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PSet1 的变更日志载荷：借用最终增量集合用于监听与同步编码。 */
public class Set1Change<V> extends BeanChange {
	/** 加入项的哑值：非 null（PRESENT）表示加入，null 表示删除。 */
	public static final Object PRESENT = new Object();

	protected final Set1Meta<V> meta;
	private @Nullable HashMap<V, @Nullable Object> modified;

	public Set1Change(int varId, @Nullable Bean source, Set1Meta<V> meta, @Nullable HashMap<V, @Nullable Object> modified) {
		super(varId, source);
		this.meta = meta;
		this.modified = modified;
	}

	public final HashMap<V, @Nullable Object> getModified() {
		return modified != null ? modified : (modified = new HashMap<>());
	}

	@Override
	public void encode(ByteBuffer bb) {
		SetDeltaCodec.encode(bb, meta.valueCodec, modified);
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" modified:");
		ByteBuffer.BuildSortedString(sb, modified);
		return sb.toString();
	}
}
