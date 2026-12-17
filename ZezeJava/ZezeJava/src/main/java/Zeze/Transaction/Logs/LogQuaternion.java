package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Quaternion;
import Zeze.Serialize.Vector2;
import Zeze.Serialize.Vector2Int;
import Zeze.Serialize.Vector3;
import Zeze.Serialize.Vector3Int;
import Zeze.Serialize.Vector4;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Log;
import Zeze.Transaction.TransactionLog;

/** Quaternion 字段事务日志与增量编码载荷。 */
public class LogQuaternion extends Log implements TransactionLog {
	private final Bean belong;
	private final VarHandle vh;
	public Quaternion value;

	public LogQuaternion(Bean belong, int varId, VarHandle vh, Quaternion value) {
		super(varId);
		this.belong = belong;
		this.vh = vh;
		this.value = value;
	}

	@Override
	public final Bean getBelong() {
		return belong;
	}

	@Override
	public void commit() {
		vh.set(belong, value);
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

	@Override
	public Vector2 vector2Value() {
		return new Vector2(value);
	}

	@Override
	public Vector2Int vector2IntValue() {
		return new Vector2Int(value);
	}

	@Override
	public Vector3 vector3Value() {
		return new Vector3(value);
	}

	@Override
	public Vector3Int vector3IntValue() {
		return new Vector3Int(value);
	}

	@Override
	public Vector4 vector4Value() {
		return new Vector4(value);
	}

	@Override
	public Quaternion quaternionValue() {
		return value;
	}
}
