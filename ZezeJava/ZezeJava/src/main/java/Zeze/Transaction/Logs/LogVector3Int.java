package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Vector3Int;
import Zeze.Transaction.Bean;

/** Vector3Int 字段事务日志与增量编码载荷。 */
public final class LogVector3Int extends FieldLog {
	public final Vector3Int value;

	public LogVector3Int(Bean belong, int varId, VarHandle vh, Vector3Int value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
	}

	@Override
	public int wireType() {
		return IByteBuffer.VECTOR3INT;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteVector3Int(value);
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}
}
