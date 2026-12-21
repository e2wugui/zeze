package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;

/** short 字段事务日志与增量编码载荷。 */
public final class LogShort extends FieldLog {
	public final short value;

	public LogShort(Bean belong, int varId, VarHandle vh, short value) {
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
		bb.WriteInt(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
