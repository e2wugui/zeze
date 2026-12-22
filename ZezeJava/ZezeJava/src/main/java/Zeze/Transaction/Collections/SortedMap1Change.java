package Zeze.Transaction.Collections;

import java.util.Comparator;
import java.util.Map;
import java.util.SortedMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import org.jspecify.annotations.Nullable;

/** PSortedMap1 变更日志载荷：用于同进程监听与增量编码。 */
public final class SortedMap1Change<K extends Comparable<K>, V> extends BeanChange {
	private final SortedMap1Meta<K, V> meta;
	/** 结构增量：value 非 null 为替换项，null 为删除标记；沿用源比较器折叠等价键。 */
	private final @Nullable Map<K, @Nullable V> modified;

	SortedMap1Change(int varId, @Nullable Bean source, SortedMap1Meta<K, V> meta, @Nullable Map<K, @Nullable V> modified) {
		super(varId, source);
		this.meta = meta;
		this.modified = modified;
	}

	@Nullable Comparator<? super K> comparator() {
		return modified instanceof SortedMap<K, @Nullable V> sorted ? sorted.comparator() : null;
	}

	/** 一次遍历结构变更。新增或完整替换调用 upsert，删除调用 remove。 */
	public void forEachModified(BiConsumer<? super K, ? super V> upsert, Consumer<? super K> remove) {
		MapDeltaCodec.forEachModified(modified, upsert, remove);
	}

	@Override
	public void encode(ByteBuffer bb) {
		MapDeltaCodec.encodeValues(bb, meta, meta.valueCodec, modified);
	}
}
