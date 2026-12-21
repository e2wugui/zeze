package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Vector2;
import Zeze.Transaction.Bean;

/** Vector2 字段事务日志与增量编码载荷。 */
public final class LogVector2 extends FieldLog {
	public final Vector2 value;

	public LogVector2(Bean belong, int varId, VarHandle vh, Vector2 value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
	}

	@Override
	public int wireType() {
		return IByteBuffer.VECTOR2;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteVector2(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
