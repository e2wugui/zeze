package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;

/** boolean 字段事务日志与增量编码载荷。 */
public final class LogBool extends FieldLog {
	public final boolean value;

	public LogBool(Bean belong, int varId, VarHandle vh, boolean value) {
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
		bb.WriteBool(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
