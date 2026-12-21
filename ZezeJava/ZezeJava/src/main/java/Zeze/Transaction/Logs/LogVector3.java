package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Vector3;
import Zeze.Transaction.Bean;

/** Vector3 字段事务日志与增量编码载荷。 */
public final class LogVector3 extends FieldLog {
	public final Vector3 value;

	public LogVector3(Bean belong, int varId, VarHandle vh, Vector3 value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
	}

	@Override
	public int wireType() {
		return IByteBuffer.VECTOR3;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteVector3(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
