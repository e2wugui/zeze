package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;

/** float 字段事务日志与增量编码载荷。 */
public final class LogFloat extends FieldLog {
	public final float value;

	public LogFloat(Bean belong, int varId, VarHandle vh, float value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
	}

	@Override
	public int wireType() {
		return IByteBuffer.FLOAT;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteFloat(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
