package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Vector2Int;
import Zeze.Transaction.Bean;

/** Vector2Int 字段事务日志与增量编码载荷。 */
public final class LogVector2Int extends FieldLog {
	public final Vector2Int value;

	public LogVector2Int(Bean belong, int varId, VarHandle vh, Vector2Int value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
	}

	@Override
	public int wireType() {
		return IByteBuffer.VECTOR2INT;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteVector2Int(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
