package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import Zeze.Collections.Persistents;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import org.pcollections.PVector;

/** 在事务集合与 Data 集合之间逐项转换，列表追加元素，映射按键写入。 */
final class CollectionData {
	private CollectionData() {
	}

	@SuppressWarnings("unchecked")
	static <B extends Bean, D extends Data> void toBeanList(Collection<D> fromDataList, Collection<B> toBeanList) {
		if (fromDataList instanceof List<D> list && list instanceof RandomAccess) {
			for (int i = 0, n = list.size(); i < n; i++)
				toBeanList.add((B)list.get(i).toBean());
		} else {
			for (var data : fromDataList)
				toBeanList.add((B)data.toBean());
		}
	}

	@SuppressWarnings("unchecked")
	static <B extends Bean, D extends Data> void toDataList(Collection<B> fromBeanList, Collection<D> toDataList) {
		if (toDataList instanceof ArrayList<D> arr)
			arr.ensureCapacity(arr.size() + fromBeanList.size());
		if (fromBeanList instanceof PVector<B> vec) {
			Persistents.forEach(vec, toDataList, (dst, bean) -> dst.add((D)bean.toData()));
		} else {
			for (var bean : fromBeanList)
				toDataList.add((D)bean.toData());
		}
	}

	@SuppressWarnings("unchecked")
	static <K, B extends Bean, D extends Data> void toBeanMap(Map<K, D> fromDataMap, Map<K, B> toBeanMap) {
		fromDataMap.forEach((k, v) -> toBeanMap.put(k, (B)v.toBean()));
	}

	@SuppressWarnings("unchecked")
	static <K, B extends Bean, D extends Data> void toDataMap(Map<K, B> fromBeanMap, Map<K, D> toDataMap) {
		fromBeanMap.forEach((k, v) -> toDataMap.put(k, (D)v.toData()));
	}
}
