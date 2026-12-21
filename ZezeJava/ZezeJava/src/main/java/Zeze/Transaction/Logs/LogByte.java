package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;

/** byte 字段事务日志与增量编码载荷。 */
public final class LogByte extends FieldLog {
	public final byte value;

	public LogByte(Bean belong, int varId, VarHandle vh, byte value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
	}

	@Override
	public int wireType() {
		return IByteBuffer.INTEGER;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteLong(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
