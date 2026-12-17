package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Log;
import Zeze.Transaction.TransactionLog;

/** boolean 字段事务日志与增量编码载荷。 */
public class LogBool extends Log implements TransactionLog {
	private final Bean belong;
	private final VarHandle vh;
	public boolean value;

	public LogBool(Bean belong, int varId, VarHandle vh, boolean value) {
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
		return IByteBuffer.INTEGER;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteBool(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}

	@Override
	public boolean booleanValue() {
		return value;
	}

	@Override
	public long longValue() {
		return value ? 1 : 0;
	}

	@Override
	public double doubleValue() {
		return value ? 1 : 0;
	}
}
