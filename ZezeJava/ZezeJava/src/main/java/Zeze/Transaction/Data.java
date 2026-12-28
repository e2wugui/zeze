package Zeze.Transaction;

import Zeze.Util.Str;
import Zeze.Util.Task;

/**
 * Data 是 Bean 的独立数据副本，不参与事务管理。
 *
 * <p>适用于保存快照、跨事务传递和独立修改数据。
 * 可通过 {@link #toBean()} 转换为未受管 Bean。
 *
 * @see Bean
 */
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
