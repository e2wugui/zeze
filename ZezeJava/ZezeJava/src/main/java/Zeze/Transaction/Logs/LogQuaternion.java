package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Quaternion;
import Zeze.Transaction.Bean;

/** Quaternion 字段事务日志与增量编码载荷。 */
public final class LogQuaternion extends FieldLog {
	public final Quaternion value;

	public LogQuaternion(Bean belong, int varId, VarHandle vh, Quaternion value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
	}

	@Override
	public int wireType() {
		return IByteBuffer.VECTOR4;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteQuaternion(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
