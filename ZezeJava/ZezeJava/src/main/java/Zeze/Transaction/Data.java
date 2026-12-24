package Zeze.Transaction;

import java.util.ArrayList;
import java.util.Map;

import Zeze.Util.Str;
import Zeze.Util.Task;

/** Bean 的纯数据形态：与 Bean 可互转（toBean/assign），用于脱离事务的快照拷贝与传输。 */
public abstract non-sealed class Data implements TypedSerializable, Cloneable {
	// 必须兼容旧的Bean，
	@Override
	public long typeId() {
		return toBean().typeId();
	}

	public abstract void assign(Bean b); // 用于DynamicBeanData.assign(DynamicBean);

	public abstract Bean toBean();

	public abstract void reset(); // 重置Data的所有字段

	public abstract Data copy();

	@SuppressWarnings("unchecked")
	public static <D extends Data> void copyList(ArrayList<D> src, ArrayList<D> dst) {
		dst.clear();
		int n = src.size();
		if (n == 0)
			return;
		dst.ensureCapacity(n);
		for (int i = 0; i < n; i++)
			dst.add((D)src.get(i).copy());
	}

	@SuppressWarnings("unchecked")
	public static <K, D extends Data> void copyMap(Map<K, D> src, Map<K, D> dst) {
		dst.clear();
		if (!src.isEmpty())
			src.forEach((k, v) -> dst.put(k, (D)v.copy()));
	}

	public void buildString(StringBuilder sb, int level) {
		sb.append(Str.indent(level)).append('{').append(this).append('}');
	}

	/**
	 * @return 浅拷贝. 深拷贝应该用copy方法
	 */
	@Override
	public Data clone() {
		try {
			return (Data)super.clone();
		} catch (CloneNotSupportedException e) {
			throw Task.forceThrow(e);
		}
	}
}
