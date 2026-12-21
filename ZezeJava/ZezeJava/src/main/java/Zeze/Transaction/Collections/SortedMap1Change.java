package Zeze.Transaction.Collections;

import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PSortedMap1 变更日志载荷：用于同进程监听与增量编码。 */
public class SortedMap1Change<K extends Comparable<K>, V> extends BeanChange {
	protected final SortedMap1Meta<K, V> meta;
	private final @Nullable Comparator<? super K> comparator;
	/** 结构增量：value 非 null 为替换项，null 为删除标记；沿用源比较器折叠等价键。 */
	private @Nullable Map<K, @Nullable V> modified;

	public SortedMap1Change(int varId, @Nullable Bean source, @Nullable Comparator<? super K> comparator,
						 SortedMap1Meta<K, V> meta, @Nullable Map<K, @Nullable V> modified) {
		super(varId, source);
		this.meta = meta;
		this.comparator = comparator;
		this.modified = modified;
	}

	public final Map<K, @Nullable V> getModified() {
		return modified != null ? modified : (modified = new TreeMap<>(comparator));
	}

	@Override
	public void encode(ByteBuffer bb) {
		MapDeltaCodec.encodeValues(bb, meta, meta.valueCodec, modified);
	}
}
