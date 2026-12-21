package Zeze.Transaction.Collections;

import java.util.HashMap;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PMap1 变更日志载荷：用于同进程监听与增量编码。 */
public class Map1Change<K, V> extends BeanChange {
	protected final Map1Meta<K, V> meta;
	/** 结构增量：value 非 null 为替换项，null 为删除标记。 */
	private @Nullable HashMap<K, @Nullable V> modified;

	public Map1Change(int varId, @Nullable Bean source, Map1Meta<K, V> meta, @Nullable HashMap<K, @Nullable V> modified) {
		super(varId, source);
		this.meta = meta;
		this.modified = modified;
	}

	public final HashMap<K, @Nullable V> getModified() {
		return modified != null ? modified : (modified = new HashMap<>());
	}

	@Override
	public void encode(ByteBuffer bb) {
		MapDeltaCodec.encodeValues(bb, meta, meta.valueCodec, modified);
	}
}
