package Zeze.Transaction.Collections;

import java.util.Collections;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Log;
import org.jspecify.annotations.Nullable;

/** Map2 消费日志的共用载荷；具体家族只决定容器、键顺序和最终源值的定位。 */
abstract class LogMap2Base<K, V extends Bean, M extends BeanValueMapMeta<K, V>> extends LogBean {
	final M meta;
	/**
	 * 结构增量单容器：value 非 null 为替换项，null 为删除标记。
	 * 与 changedWithKey（原位修改）互斥由 addChild 单查找保证（替换/删除直接吸收键槽）。
	 */
	private @Nullable Map<K, @Nullable V> modified;
	private @Nullable Map<K, LogBean> changedWithKey;

	LogMap2Base(int varId, @Nullable Bean self, M meta, @Nullable Map<K, @Nullable V> modified) {
		super(varId, self);
		this.meta = meta;
		this.modified = modified;
	}

	abstract <T extends @Nullable Object> Map<K, T> newMap();

	abstract boolean isCurrentValue(Bean source, K key, Bean value);

	public Map<K, @Nullable V> getModified() {
		var values = modified;
		return values != null ? values : (modified = newMap());
	}

	public Map<K, LogBean> getChangedWithKey() {
		var edits = changedWithKey;
		return edits != null ? edits : (changedWithKey = newMap());
	}

	// 内部只读入口不为已知为空的部分分配容器。
	final Map<K, @Nullable V> modifiedForRead() {
		return modified != null ? modified : Collections.emptyMap();
	}

	final Map<K, LogBean> changedForRead() {
		return changedWithKey != null ? changedWithKey : Collections.emptyMap();
	}

	/**
	 * 提交监听回调中遍历新增、替换和原位修改后的值。每项一次，顺序未定义。
	 * 源 Bean 只可在回调内读取。遍历前校验全部原位修改。
	 */
	public final void forEachUpsert(BiConsumer<? super K, ? super V> action) {
		if (getThis() == null)
			throw new IllegalStateException("listener projection requires a collected source log");
		var changed = changedForRead();
		// 在任何业务 action 前拒绝缺少源 Bean 的增量，避免半次投影产生副作用。
		for (var edit : changed.values())
			requireSourceValue(edit);
		// 收集时已过滤被 modified 覆盖的字段修改（addChild 单查找），两个更新部分互斥。
		modifiedForRead().forEach((key, value) -> {
			if (value != null)
				action.accept(key, value);
		});
		for (var entry : changed.entrySet())
			//noinspection unchecked
			action.accept(entry.getKey(), (V)requireSourceValue(entry.getValue()));
	}

	/** 在源提交的同步监听回调中遍历删除键（modified 中 value 为 null 的槽位）；约束同 forEachUpsert()。 */
	public final void forEachRemoved(Consumer<? super K> action) {
		if (getThis() == null)
			throw new IllegalStateException("listener projection requires a collected source log");
		modifiedForRead().forEach((key, value) -> {
			if (value == null)
				action.accept(key);
		});
	}

	@Override
	public void encode(ByteBuffer bb) {
		// 先编结构变更（removed、replaced），后编原位修改（changedWithKey），供接收端单遍流式应用。
		var m = modifiedForRead();
		var keyEncoder = meta.keyEncoder;
		int replacedCount = 0;
		for (var e : m.entrySet())
			if (e.getValue() != null)
				replacedCount++;
		int last = 0;
		if (replacedCount != m.size()) {
			last = bb.WriteTag(0, 1, IByteBuffer.LIST);
			bb.WriteListType(m.size() - replacedCount, meta.keyEncodeType);
			for (var e : m.entrySet())
				if (e.getValue() == null)
					keyEncoder.accept(bb, e.getKey());
		}
		if (replacedCount != 0) {
			last = bb.WriteTag(last, 2, IByteBuffer.MAP);
			bb.WriteMapType(replacedCount, meta.keyEncodeType, meta.valueEncodeType);
			for (var e : m.entrySet()) {
				var v = e.getValue();
				if (v != null) {
					keyEncoder.accept(bb, e.getKey());
					v.encode(bb);
				}
			}
		}
		var edits = changedForRead();
		if (!edits.isEmpty()) {
			bb.WriteTag(last, 3, IByteBuffer.MAP);
			bb.WriteMapType(edits.size(), meta.keyEncodeType, IByteBuffer.BEAN);
			for (var e : edits.entrySet()) {
				keyEncoder.accept(bb, e.getKey());
				e.getValue().encode(bb);
			}
		}
		bb.WriteByte(0);
	}

	private static Bean requireSourceValue(LogBean child) {
		var item = child.getThis();
		if (item == null)
			throw new IllegalStateException("map change requires a source Bean");
		return item;
	}

	@Override
	public boolean addChild(Bean source, Log vlog) {
		var child = (LogBean)vlog;
		var item = requireSourceValue(child);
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
		return getChangedWithKey().putIfAbsent(key, child) == null;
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
