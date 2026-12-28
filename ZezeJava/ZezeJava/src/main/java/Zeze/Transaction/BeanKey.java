package Zeze.Transaction;

import java.util.ArrayList;
import Zeze.Serialize.Encodable;

/**
 * 以字段值确定相等性和排序关系的键对象。
 *
 * <p>多个字段可以共同组成一个键，用于标识表中的记录或集合中的元素。
 * 作为键使用期间，字段值必须保持不变。
 *
 * <p>BeanKey 不参与 Bean 的事务修改追踪。
 *
 * @see Bean
 */
public interface BeanKey extends Encodable {
	default ArrayList<VariableMeta> variables() {
		return new ArrayList<>();
	}
}
