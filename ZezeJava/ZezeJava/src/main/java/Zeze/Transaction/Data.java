package Zeze.Transaction;

import Zeze.Util.Str;
import Zeze.Util.Task;

/**
* Data 是独立于事务管理的可变数据对象。
*
* <p>字段和集合可以直接读写，修改立即生效，
* 不受事务提交或回滚的影响。
*
* <p>适用于保存数据快照、跨事务传递和独立处理数据。
*
* <p>对于同时生成 Bean 和 Data 的类型，
* 可通过 {@link Bean#toData()} 和 {@link #toBean()}
* 在两种数据表示之间转换，转换后的对象彼此独立。
*
* @see Bean
*/
public abstract non-sealed class Data implements TypedSerializable, Cloneable {
	/**
	* 返回类型标识，与对应 Bean 的类型标识一致。
	* 生成的 Data 直接返回 TYPEID，默认实现通过转换为 Bean 获取。
	*/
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
