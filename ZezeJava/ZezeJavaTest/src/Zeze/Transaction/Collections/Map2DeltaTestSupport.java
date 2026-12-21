package Zeze.Transaction.Collections;

import java.util.function.Consumer;

import Zeze.Transaction.Bean;
import Zeze.Transaction.Locks;
import Zeze.Transaction.Map2TestSupport;
import Zeze.Transaction.Transaction;

/** Source write-intent fixture with a real final savepoint and the production change-export hook. */
public final class Map2DeltaTestSupport {
	private Map2DeltaTestSupport() {
	}

	/** 为比较器测试初始化底层状态，无须公开具体的事务日志子类。 */
	public static <K extends Comparable<K>, V> void initSortedMap(
			PSortedMap<K, V> source, org.pcollections.PSortedMap<K, V> value) {
		new SortedMapTxnLog<>(source, value).commit();
	}

	public static <K, V extends Bean> Map2Change<K, V> map(
		PMap2<K, V> map, Consumer<MapTxnLog<K, V>> edit) {
		Map2TestSupport.attach(map);
		var transaction = Transaction.create(new Locks());
		transaction.begin();
		try {
			var delta = new TrackedBeanMapTxnLog<K, V>(map, map.getMap());
			transaction.putLog(delta);
			edit.accept(delta);
			delta.commit();
			return (Map2Change<K, V>)map.createChange(delta);
		} finally {
			Transaction.destroy();
		}
	}

	public static <K extends Comparable<K>, V extends Bean> SortedMap2Change<K, V> sorted(
		PSortedMap2<K, V> map, Consumer<SortedMapTxnLog<K, V>> edit) {
		Map2TestSupport.attach(map);
		var transaction = Transaction.create(new Locks());
		transaction.begin();
		try {
			var delta = new TrackedBeanSortedMapTxnLog<K, V>(map, map.getMap());
			transaction.putLog(delta);
			edit.accept(delta);
			delta.commit();
			return (SortedMap2Change<K, V>)map.createChange(delta);
		} finally {
			Transaction.destroy();
		}
	}
}
