package Zeze.Util;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Objects;

/**
 * 用ArrayList存储对象的identity对象集合，只能存放少量的对象，最多几百个。
 *
 * @param <T>
 */
public class SmallIdentitySet<T> {
	@Nullable ArrayList<T> objects;

	public boolean isEmpty() {
		return objects == null || objects.isEmpty();
	}

	public boolean contains(@Nullable T key) {
		if (key == null)
			return false;
		if (objects == null)
			return false;
		return find(objects, key) >= 0;
	}

	public boolean add(T key) {
		Objects.requireNonNull(key);
		if (objects == null)
			objects = new ArrayList<>();
		var idx = find(objects, key);
		if (idx < 0) {
			objects.add(key);
			return true;
		}
		return false;
	}

	public boolean remove(@Nullable T key) {
		if (key == null)
			return false;
		if (objects == null)
			return false;
		var idx = find(objects, key);
		if (idx < 0)
			return false;
		objects.remove(idx);
		if (objects.isEmpty())
			objects = null;
		return true;
	}

	private static <T> int find(ArrayList<T> objects, T key) {
		for (var i = 0; i < objects.size(); ++i) {
			if (objects.get(i) == key)
				return i;
		}
		return -1;
	}
}
