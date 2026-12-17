package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Encodable;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Log;
import Zeze.Transaction.TransactionLog;

/** BeanKey 字段事务日志与增量编码载荷。 */
public class LogBeanKey<T extends Encodable> extends Log implements TransactionLog {
	private final Bean belong;
	private final VarHandle vh;
	public T value;

	public LogBeanKey(Bean belong, int varId, VarHandle vh, T value) {
		super(varId);
		this.belong = belong;
		this.vh = vh;
		this.value = value;
	}

	@Override
	public final Bean getBelong() {
		return belong;
	}

	@Override
	public void commit() {
		vh.set(belong, value);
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
