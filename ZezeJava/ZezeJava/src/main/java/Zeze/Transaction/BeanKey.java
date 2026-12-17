package Zeze.Transaction;

import java.util.ArrayList;
import Zeze.Serialize.Encodable;

/**
 * 可作 key 使用的 Bean 接口。完整键遵守 {@link Bean} 的 BEAN 编码契约，
 * 静态 readFrom 与通用 SkipUnknownField(BEAN) 必须停在同一位置。
 */
public interface BeanKey extends Encodable {
	default ArrayList<VariableMeta> variables() {
		return new ArrayList<>();
	}
}
