package Zeze.Transaction.Collections;

import java.util.Collections;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Change;
import Zeze.Util.Action3;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;

/** Map2 消费日志的共用载荷；具体家族只决定容器、键顺序和最终源值的定位。 */
abstract class Map2ChangeBase<K, V extends Bean, M extends BeanValueMapMeta<K, V>> extends BeanChange {
	final M meta;
	/**
	 * 结构增量单容器：value 非 null 为替换项，null 为删除标记。
	 * 与 changedWithKey（原位修改）互斥由 addChild 单查找保证（替换/删除直接吸收键槽）。
	 */
	private final @Nullable Map<K, @Nullable V> modified;
	// 仅 addChild 写入，子节点的 final 源引用已验证非空，并与收集时的最终值是同一实例。
	private @Nullable Map<K, BeanChange> changedWithKey;

	Map2ChangeBase(int varId, @Nullable Bean self, M meta, @Nullable Map<K, @Nullable V> modified) {
		super(varId, self);
		this.meta = meta;
		this.modified = modified;
	}

	abstract <T extends @Nullable Object> Map<K, T> newMap();

	abstract boolean isCurrentValue(Bean source, K key, Bean value);

	/** 一次遍历结构变更。新增或完整替换调用 upsert，删除调用 remove。 */
	public final void forEachModified(BiConsumer<? super K, ? super V> upsert, Consumer<? super K> remove) {
		if (modified != null) {
			modified.forEach((key, value) -> {
				if (value != null)
					upsert.accept(key, value);
				else
					remove.accept(key);
			});
		}
	}

	/** 仅遍历原位编辑，依次提供键、借用的最终值和子变更。回调抛出异常时立即停止并原样传递。 */
	public final void forEachChanged(Action3<? super K, ? super V, ? super BeanChange> action) {
		var edits = changedWithKey;
		if (edits == null)
			return;
		try {
			for (var entry : edits.entrySet()) {
				var child = entry.getValue();
				var item = child.getSource();
				assert item != null;
				//noinspection unchecked
				action.run(entry.getKey(), (V)item, child);
			}
		} catch (Exception e) {
			throw Task.forceThrow(e);
		}
	}

	// 内部只读入口不为已知为空的部分分配容器。
	final Map<K, @Nullable V> modifiedForRead() {
		return modified != null ? modified : Collections.emptyMap();
	}

	private Map<K, BeanChange> changedForRead() {
		return changedWithKey != null ? changedWithKey : Collections.emptyMap();
	}

	@Override
	public void encode(ByteBuffer bb) {
		MapDeltaCodec.encodeBeans(bb, meta, modifiedForRead(), changedForRead());
	}

	@Override
	protected boolean addChild(Bean source, Change vlog) {
		var child = (BeanChange)vlog;
		var item = child.getSource();
		if (item == null)
			throw new IllegalStateException("map change requires a source Bean");
		var mapKey = item.mapKey();
		if (mapKey == null)
			throw new IllegalStateException("map change requires a source key");
		//noinspection unchecked
		var key = (K)mapKey;
		if (modified != null && modified.containsKey(key)
				|| !isCurrentValue(source, key, item)) {
			// 过滤被替换、删除和陈旧引用的字段修改，仍保留空 Map 节点及源 Record 回调。
			return true;
		}
		var edits = changedWithKey;
		if (edits == null)
			changedWithKey = edits = newMap();
		return edits.putIfAbsent(key, child) == null;
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		sb.append(" modified:");
		ByteBuffer.BuildSortedString(sb, modifiedForRead());
		sb.append(" changed:");
		ByteBuffer.BuildSortedString(sb, changedForRead());
		return sb.toString();
	}
}
