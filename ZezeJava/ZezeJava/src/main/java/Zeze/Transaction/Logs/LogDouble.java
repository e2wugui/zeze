package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;

/** double 字段事务日志与增量编码载荷。 */
public final class LogDouble extends FieldLog {
	public final double value;

	public LogDouble(Bean belong, int varId, VarHandle vh, double value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
	}

	@Override
	public int wireType() {
		return IByteBuffer.DOUBLE;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteDouble(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
