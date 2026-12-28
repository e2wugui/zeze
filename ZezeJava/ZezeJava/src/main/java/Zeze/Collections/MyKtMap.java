package Zeze.Collections;

import java.util.AbstractMap;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;
import org.pcollections.PMap;

import Zeze.Transaction.Collections.PersistentHashMap;

/**
 * 基于自移植 {@link PersistentHashMap}（CHAMP）的 {@link PMap} 实现，经 {@link Persistents#map()} 构建。
 * 契约与 {@link KtMap} 一致：无变化操作返回同一实例，迭代无序，entrySet 只读。
 */
@SuppressWarnings("deprecation") // PCollections 已弃用原地写入方法，适配类仍需实现或继承这些方法。
public final class MyKtMap<K, V extends @Nullable Object> extends AbstractMap<K, V> implements PMap<K, V> {
	private final PersistentHashMap<K, V> kt;

	private MyKtMap(PersistentHashMap<K, V> kt) {
		this.kt = kt;
	}

	public static <K, V extends @Nullable Object> MyKtMap<K, V> empty() {
		return new MyKtMap<>(PersistentHashMap.empty());
	}

	// ===== 读 =====

	@Override
	public int size() {
		return kt.size();
	}

	@Override
	public boolean isEmpty() {
		return kt.isEmpty();
	}

	@Override
	public @Nullable V get(Object key) {
		return kt.get(key);
	}

	@Override
	public boolean containsKey(Object key) {
		return kt.containsKey(key);
	}

	@Override
	public boolean containsValue(Object value) {
		return kt.containsValue(value);
	}

	@Override
	public Set<Entry<K, V>> entrySet() {
		return kt.entrySet();
	}

	@Override
	public void forEach(BiConsumer<? super K, ? super V> action) {
		kt.forEach(action);
	}

	<R> MyKtMap<K, R> mapValues(BiFunction<? super K, ? super V, ? extends R> mapper) {
		return new MyKtMap<>(kt.mapValues(mapper));
	}

	static <K, T, R> MyKtMap<K, R> fromMap(Map<K, T> src, BiFunction<? super K, ? super T, ? extends R> mapper) {
		var b = PersistentHashMap.<K, R>empty().builder();
		src.forEach((k, v) -> b.put(k, mapper.apply(k, v)));
		return new MyKtMap<>(b.build());
	}

	static <K, V> MyKtMap<K, V> build(Consumer<Map<K, V>> filler) {
		var b = PersistentHashMap.<K, V>empty().builder();
		filler.accept(b);
		return new MyKtMap<>(b.build());
	}

	// ===== 持久化写 =====

	@Override
	public PMap<K, V> plus(K key, V value) {
		// 按引用身份判等（不用 equals）：PMap2 依赖可变 bean 实例身份追踪变更，不同实例须入核。
		if (kt.get(key) == value && (value != null || kt.containsKey(key)))
			return this;
		return new MyKtMap<>(kt.putting(key, value));
	}

	@Override
	public PMap<K, V> minus(Object key) {
		var n = kt.removing(key);
		return n == kt ? this : new MyKtMap<>(n);
	}

	@Override
	public PMap<K, V> plusAll(Map<? extends K, ? extends V> m) {
		if (m.isEmpty())
			return this;
		if (kt.isEmpty() && m instanceof MyKtMap<?, ?> other) {
			//noinspection unchecked
			return (MyKtMap<K, V>)other;
		}
		if (!Persistents.BULK) {
			var n = kt;
			for (var e : m.entrySet()) {
				// 同实例守卫（语义见 plus）：全同实例批量返回同一实例。
				if (n.get(e.getKey()) != e.getValue() || e.getValue() == null && !n.containsKey(e.getKey()))
					n = n.putting(e.getKey(), e.getValue());
			}
			return n == kt ? this : new MyKtMap<>(n);
		}
		var b = kt.builder();
		if (m instanceof MyKtMap<?, ?> other) {
			//noinspection unchecked
			b.putAll((PersistentHashMap<? extends K, ? extends V>)other.kt);
		} else
			m.forEach(b::put);
		var built = b.build();
		return built == kt ? this : new MyKtMap<>(built);
	}

	@Override
	public PMap<K, V> minusAll(Collection<?> c) {
		if (c.isEmpty())
			return this;
		if (!Persistents.BULK) {
			var n = kt;
			for (var k : c)
				n = n.removing(k);
			return n == kt ? this : new MyKtMap<>(n);
		}
		var b = kt.builder();
		boolean changed = false;
		for (var k : c) {
			int oldSize = b.size();
			b.remove(k);
			changed |= b.size() != oldSize;
		}
		return changed ? new MyKtMap<>(b.build()) : this;
	}

	// ===== 可变写：不可变实现恒 UOE =====

	@Override
	public @Nullable V put(K key, V value) {
		throw new UnsupportedOperationException();
	}

	@Override
	public @Nullable V remove(Object key) {
		throw new UnsupportedOperationException();
	}

	@Override
	public void putAll(Map<? extends K, ? extends V> m) {
		throw new UnsupportedOperationException();
	}

	@Override
	public void clear() {
		throw new UnsupportedOperationException();
	}
}
