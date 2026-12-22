package Zeze.Transaction.Collections;

import java.util.HashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import org.jspecify.annotations.Nullable;

/** PMap1 变更日志载荷：用于同进程监听与增量编码。 */
public final class Map1Change<K, V> extends BeanChange {
	private final Map1Meta<K, V> meta;
	/** 结构增量：value 非 null 为替换项，null 为删除标记。 */
	private final @Nullable HashMap<K, @Nullable V> modified;

	public Map1Change(int varId, @Nullable Bean source, Map1Meta<K, V> meta, @Nullable HashMap<K, @Nullable V> modified) {
		super(varId, source);
		this.meta = meta;
		this.modified = modified;
	}

	/** 一次遍历结构变更。新增或完整替换调用 upsert，删除调用 remove。 */
	public void forEachModified(BiConsumer<? super K, ? super V> upsert, Consumer<? super K> remove) {
		if (modified != null) {
			modified.forEach((key, value) -> {
				if (value != null)
					upsert.accept(key, value);
				else
					remove.accept(key);
			});
		}
	}

	@Override
	public void encode(ByteBuffer bb) {
		MapDeltaCodec.encodeValues(bb, meta, meta.valueCodec, modified);
	}
}
