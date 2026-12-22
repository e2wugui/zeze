package Zeze.Transaction.Collections;

import java.util.HashMap;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import org.jspecify.annotations.Nullable;

/** PSet1 的变更日志载荷：借用最终增量集合用于监听与同步编码。 */
public final class Set1Change<V> extends BeanChange {
	private final Set1Meta<V> meta;
	private final @Nullable HashMap<V, @Nullable Object> modified;

	public Set1Change(int varId, @Nullable Bean source, Set1Meta<V> meta, @Nullable HashMap<V, @Nullable Object> modified) {
		super(varId, source);
		this.meta = meta;
		this.modified = modified;
	}

	/** 一次遍历结构变更，按元素的最终操作分别通知加入或删除。 */
	public void forEachModified(Consumer<? super V> add, Consumer<? super V> remove) {
		if (modified != null) {
			modified.forEach((item, marker) -> {
				if (marker != null)
					add.accept(item);
				else
					remove.accept(item);
			});
		}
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
