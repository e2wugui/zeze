package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Encodable;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;

/** BeanKey 字段事务日志与增量编码载荷。 */
public final class LogBeanKey<T extends Encodable> extends FieldLog {
	public final T value;

	public LogBeanKey(Bean belong, int varId, VarHandle vh, T value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
	}

	@Override
	public int wireType() {
		return IByteBuffer.BEAN;
	}

	@Override
	public void encode(ByteBuffer bb) {
		value.encode(bb);
	}

	@Override
	public String toString() {
		return value.toString();
	}
}
