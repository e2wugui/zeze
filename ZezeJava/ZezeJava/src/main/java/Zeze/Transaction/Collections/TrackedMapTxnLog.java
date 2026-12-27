package Zeze.Transaction.Collections;

import java.util.HashMap;

import org.jspecify.annotations.Nullable;

/** Map 事务结构增量：共享增删、保存点与合并规则，普通值按 equals、Bean 按对象身份判断变化。 */
final class TrackedMapTxnLog<K, V> extends MapTxnLog<K, V> implements MapTxnLogBase.Delta<K, V> {

	/** 结构增量：value 非 null 为替换项，null 为删除标记，单槽位天然保持互斥。 */
	private @Nullable HashMap<K, @Nullable V> modified;

	TrackedMapTxnLog(PMap<K, V> source, org.pcollections.PMap<K, V> value) {
		super(source, value);
	}

	@Override
	public TrackedMapTxnLog<K, V> beginSavepoint() {
		return new TrackedMapTxnLog<>(source, getValue());
	}

	@Override
	Delta<K, V> delta() {
		return this;
	}

	@Override
	public @Nullable HashMap<K, @Nullable V> getModified() {
		return modified;
	}

	@Override
	public HashMap<K, @Nullable V> modifiedForWrite() {
		return modified != null ? modified : (modified = new HashMap<>());
	}
}
