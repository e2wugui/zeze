package Zeze.Collections;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

import org.pcollections.Empty;
import org.pcollections.PMap;
import org.pcollections.PSet;
import org.pcollections.PVector;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Encodable;

/**
 * 持久化不可变容器后端工厂（统一对外暴露 pcollections 接口）。
 * <p>通过系统属性 {@code zeze.collections.backend} 在启动时选定实现：
 * <ul>
 *   <li>{@code myktt}（默认）：仓库内自移植不可变容器内核，批量操作走 builder；</li>
 *   <li>{@code ktt}：kotlinx 不可变容器内核，批量操作走 builder；</li>
 *   <li>{@code kt}：kotlinx 内核，批量操作退化为逐条更新；</li>
 *   <li>{@code pcollections}：原生 pcollections 实现。</li>
 * </ul>
 * 事务集合依赖“无变更操作返回原实例”的引用恒等契约，各后端均须保持一致。
 * PSortedMap 族不经此工厂，直接使用 pcollections TreePMap。
 */
public final class Persistents {
	/** 当前选定的后端名称。 */
	public static final String BACKEND = backend();

	static final boolean USE_KT = "kt".equals(BACKEND) || "ktt".equals(BACKEND);
	static final boolean USE_MYKT = "myktt".equals(BACKEND);

	/** 批量操作是否使用 builder（volatile 以便测试切换）。 */
	public static volatile boolean BULK = "ktt".equals(BACKEND) || USE_MYKT;

	private Persistents() {
	}

	private static String backend() {
		var v = System.getProperty("zeze.collections.backend", "myktt");
		if (!v.equals("pcollections") && !v.equals("kt") && !v.equals("ktt") && !v.equals("myktt"))
			throw new IllegalArgumentException("zeze.collections.backend: " + v + " (合法值: pcollections|kt|ktt|myktt)");
		return v;
	}

	public static <E> PVector<E> vector() {
		return USE_MYKT ? MyKtVector.<E>empty() : USE_KT ? KtVector.<E>empty() : Empty.vector();
	}

	public static <K, V> PMap<K, V> map() {
		return USE_MYKT ? MyKtMap.<K, V>empty() : USE_KT ? KtMap.<K, V>empty() : Empty.map();
	}

	public static <E> PSet<E> set() {
		return USE_MYKT ? MyKtSet.<E>empty() : USE_KT ? KtSet.<E>empty() : Empty.set();
	}

	public static <E, C> void forEach(PVector<E> list, C ctx, BiConsumer<C, ? super E> action) {
		if (list instanceof MyKtVector<E> v) {
			v.forEach(ctx, action);
		} else if (list instanceof RandomAccess) {
			for (int i = 0, n = list.size(); i < n; i++)
				action.accept(ctx, list.get(i));
		} else {
			for (var e : list)
				action.accept(ctx, e);
		}
	}

	public static void encodeList(PVector<? extends Encodable> list, ByteBuffer bb) {
		if (list instanceof MyKtVector<? extends Encodable> v) {
			v.encodeElements(bb);
		} else if (list instanceof RandomAccess) {
			for (int i = 0, n = list.size(); i < n; i++)
				list.get(i).encode(bb);
		} else {
			for (var e : list)
				e.encode(bb);
		}
	}

	public static <E> void copyTo(PVector<E> list, ArrayList<? super E> dst) {
		if (list.isEmpty())
			return;
		dst.ensureCapacity(dst.size() + list.size());
		forEach(list, dst, ArrayList::add);
	}

	public static <E, R> PVector<R> mapVector(PVector<E> list, Function<? super E, ? extends R> mapper) {
		if (list.isEmpty())
			return vector();
		if (list instanceof MyKtVector<E> v)
			return v.map(mapper);
		var tmp = new ArrayList<R>(list.size());
		if (list instanceof RandomAccess) {
			for (int i = 0, n = list.size(); i < n; i++)
				tmp.add(mapper.apply(list.get(i)));
		} else {
			for (var e : list)
				tmp.add(mapper.apply(e));
		}
		return Persistents.<R>vector().plusAll(tmp);
	}

	public static <T, R> PVector<R> mapList(List<T> src, Function<? super T, ? extends R> mapper) {
		if (src.isEmpty())
			return vector();
		if (USE_MYKT)
			return MyKtVector.fromList(src, mapper);
		var tmp = new ArrayList<R>(src.size());
		if (src instanceof RandomAccess) {
			for (int i = 0, n = src.size(); i < n; i++)
				tmp.add(mapper.apply(src.get(i)));
		} else {
			for (var item : src)
				tmp.add(mapper.apply(item));
		}
		return Persistents.<R>vector().plusAll(tmp);
	}

	public static <E> PVector<E> buildVector(int sizeHint, Consumer<Collection<E>> filler) {
		if (sizeHint == 0)
			return vector();
		if (USE_MYKT)
			return MyKtVector.build(filler);
		var tmp = new ArrayList<E>(sizeHint);
		filler.accept(tmp);
		return Persistents.<E>vector().plusAll(tmp);
	}

	public static <K, V> PMap<K, V> buildMap(int sizeHint, Consumer<Map<K, V>> filler) {
		if (sizeHint == 0)
			return map();
		if (USE_MYKT)
			return MyKtMap.build(filler);
		var tmp = HashMap.<K, V>newHashMap(sizeHint);
		filler.accept(tmp);
		return Persistents.<K, V>map().plusAll(tmp);
	}

	public static <E> PSet<E> buildSet(int sizeHint, Consumer<Collection<E>> filler) {
		if (sizeHint == 0)
			return set();
		if (USE_MYKT)
			return MyKtSet.build(filler);
		var tmp = HashSet.<E>newHashSet(sizeHint);
		filler.accept(tmp);
		return Persistents.<E>set().plusAll(tmp);
	}

	public static <K, V, R> PMap<K, R> mapMapValues(PMap<K, V> map, BiFunction<? super K, ? super V, ? extends R> mapper) {
		if (map.isEmpty())
			return map();
		if (map instanceof MyKtMap<K, V> m)
			return m.mapValues(mapper);
		var tmp = HashMap.<K, R>newHashMap(map.size());
		map.forEach((k, v) -> tmp.put(k, mapper.apply(k, v)));
		return Persistents.<K, R>map().plusAll(tmp);
	}

	public static <K, T, R> PMap<K, R> mapMap(Map<K, T> src, BiFunction<? super K, ? super T, ? extends R> mapper) {
		if (src.isEmpty())
			return map();
		if (USE_MYKT)
			return MyKtMap.fromMap(src, mapper);
		var tmp = HashMap.<K, R>newHashMap(src.size());
		src.forEach((k, v) -> tmp.put(k, mapper.apply(k, v)));
		return Persistents.<K, R>map().plusAll(tmp);
	}
}
