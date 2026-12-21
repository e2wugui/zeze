package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;

/** Binary 字段事务日志与增量编码载荷。 */
public final class LogBinary extends FieldLog {
	public final Binary value;

	public LogBinary(Bean belong, int varId, VarHandle vh, Binary value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
	}

	@Override
	public int wireType() {
		return IByteBuffer.BYTES;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteBinary(value);
	}

	@Override
	public String toString() {
		return value.toString();
	}
}
