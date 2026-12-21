package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Vector4;
import Zeze.Transaction.Bean;

/** Vector4 字段事务日志与增量编码载荷。 */
public final class LogVector4 extends FieldLog {
	public final Vector4 value;

	public LogVector4(Bean belong, int varId, VarHandle vh, Vector4 value) {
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
		bb.WriteVector4(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
