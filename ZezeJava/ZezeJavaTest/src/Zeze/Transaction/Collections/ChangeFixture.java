package Zeze.Transaction.Collections;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.ChangeCaptureMode;
import Zeze.Transaction.Locks;
import Zeze.Transaction.Map2TestSupport;
import Zeze.Transaction.Transaction;
import org.jspecify.annotations.Nullable;

/** 编码边界测试需要构造不完整的增量，所有权测试需要检查实际借用的容器。 */
public final class ChangeFixture {
	private ChangeFixture() {
	}

	public static <K, V extends MapValueBean> Map2Change<K, V> wireChange(PMap2<K, V> map) {
		return new Map2Change<>(map.variableId(), null, map.getMeta(), null);
	}

	public static <K extends Comparable<K>, V extends MapValueBean> SortedMap2Change<K, V> wireChange(PSortedMap2<K, V> map) {
		return new SortedMap2Change<>(map.variableId(), null, map.comparator(), map.getMeta(), null);
	}

	public static <K, V extends MapValueBean> Map2Change<K, V> replacement(PMap2<K, V> map, K key, V value) {
		var values = new HashMap<K, @Nullable V>();
		values.put(key, value);
		return new Map2Change<>(map.variableId(), null, map.getMeta(), values);
	}

	/** 直接编码越界下标，正常收集不会产生这样的载荷。 */
	public static <V extends Bean> ByteBuffer invalidListEdit(PList2<V> list, boolean clear, int index) {
		var bb = ByteBuffer.Allocate();
		List<ListOp<V>> ops = clear ? List2TestSupport.clearOperation() : List.of();
		ListDeltaCodec.encodeBeans(bb, ops, list.meta.valueEncodeType,
				new BeanChange[]{new BeanChange(0, null)}, new int[]{index});
		return bb;
	}

	public static <K, V extends MapValueBean> Map<K, @Nullable V> modifiedSnapshot(Map2Change<K, V> change) {
		return new LinkedHashMap<>(change.modifiedForRead());
	}

	public static <K extends Comparable<K>, V extends MapValueBean> Map<K, @Nullable V> modifiedSnapshot(SortedMap2Change<K, V> change) {
		var result = new TreeMap<K, @Nullable V>(change.comparator());
		result.putAll(change.modifiedForRead());
		return result;
	}

	/** 仅用于验证容器身份，禁止修改借用的内容。 */
	public static <K, V extends MapValueBean> Map<K, @Nullable V> borrowedModified(Map2Change<K, V> change) {
		return change.modifiedForRead();
	}

	public static <K extends Comparable<K>, V extends MapValueBean> Map<K, @Nullable V> borrowedModified(SortedMap2Change<K, V> change) {
		return change.modifiedForRead();
	}

	public static <K> Map<K, BeanChange> changedSnapshot(Map2Change<K, ?> change) {
		return copyChanged(change);
	}

	public static <K extends Comparable<K>> Map<K, BeanChange> changedSnapshot(SortedMap2Change<K, ?> change) {
		return copyChanged(change);
	}

	static <K> Map<K, BeanChange> copyChanged(Map2ChangeBase<K, ?, ?> change) {
		// 保留源比较器的键等价关系，测试读取的快照不持有内部索引。
		var result = change.<BeanChange>newMap();
		change.forEachChanged((key, value, child) -> result.put(key, child));
		return result;
	}

	public static <K, V> Map<K, @Nullable V> modifiedSnapshot(Map1Change<K, V> change) {
		var result = new LinkedHashMap<K, @Nullable V>();
		change.forEachModified(result::put, key -> result.put(key, null));
		return result;
	}

	public static <K extends Comparable<K>, V> Map<K, @Nullable V> modifiedSnapshot(SortedMap1Change<K, V> change) {
		var result = new TreeMap<K, @Nullable V>(change.comparator());
		change.forEachModified(result::put, key -> result.put(key, null));
		return result;
	}

	static <K, V extends MapValueBean> Map2Change<K, V> mapDelta(
			PMap2<K, V> map, Consumer<MapTxnLog<K, V>> edit) {
		Map2TestSupport.attach(map);
		var transaction = Transaction.create(new Locks());
		transaction.begin();
		try {
			var delta = (TrackedMapTxnLog<K, V>)map.createLog(ChangeCaptureMode.DELTA);
			transaction.putLog(delta);
			edit.accept(delta);
			delta.commit();
			return (Map2Change<K, V>)map.createChange(delta);
		} finally {
			Transaction.destroy();
		}
	}

	static <K extends Comparable<K>, V extends MapValueBean> SortedMap2Change<K, V> sortedDelta(
			PSortedMap2<K, V> map, Consumer<SortedMapTxnLog<K, V>> edit) {
		Map2TestSupport.attach(map);
		var transaction = Transaction.create(new Locks());
		transaction.begin();
		try {
			var delta = (TrackedSortedMapTxnLog<K, V>)map.createLog(ChangeCaptureMode.DELTA);
			transaction.putLog(delta);
			edit.accept(delta);
			delta.commit();
			return (SortedMap2Change<K, V>)map.createChange(delta);
		} finally {
			Transaction.destroy();
		}
	}

	@SuppressWarnings("unchecked")
	public static <K, V> CollectionTxnLog<PMap<K, V>> putMap1Delta(PMap1<K, V> map, K key, V value) {
		var log = (TrackedMapTxnLog<K, V>)map.createLog(ChangeCaptureMode.DELTA);
		log.put(key, value);
		log.commit();
		return log;
	}

	public static <V> Map<V, @Nullable Boolean> modifiedSnapshot(Set1Change<V> change) {
		var result = new LinkedHashMap<V, @Nullable Boolean>();
		change.forEachModified(item -> result.put(item, true), item -> result.put(item, null));
		return result;
	}
}
