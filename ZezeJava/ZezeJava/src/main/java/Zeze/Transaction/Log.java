package Zeze.Transaction;

import java.math.BigDecimal;

import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Quaternion;
import Zeze.Serialize.Vector2;
import Zeze.Serialize.Vector2Int;
import Zeze.Serialize.Vector3;
import Zeze.Serialize.Vector3Int;
import Zeze.Serialize.Vector4;

/** 字段变更值或容器变更载荷基类：承载可序列化的变更数据，供同进程监听与跨端增量编码。 */
public abstract class Log {
	private final int varId;

	protected Log(int varId) {
		this.varId = varId;
	}

	public final int getVariableId() {
		return varId;
	}

	public String getTypeName() {
		return getClass().getSimpleName();
	}

	/** 返回本日志在增量流中对应的 Zeze wire tag（{@link Zeze.Serialize.IByteBuffer} 常量）。 */
	public abstract int wireType();

	/** 是否需要由父 LogBean 包裹成 BYTES 长度前缀帧（容器、CollOne、DynamicBean 增量）。 */
	public boolean isFramedDelta() {
		return false;
	}

	public abstract void encode(ByteBuffer bb);

	public boolean booleanValue() {
		return longValue() != 0;
	}

	public byte byteValue() {
		return (byte)intValue();
	}

	public short shortValue() {
		return (short)intValue();
	}

	public int intValue() {
		return (int)longValue();
	}

	public long longValue() {
		throw new UnsupportedOperationException(getTypeName());
	}

	public float floatValue() {
		return (float)doubleValue();
	}

	public double doubleValue() {
		throw new UnsupportedOperationException(getTypeName());
	}

	public Binary binaryValue() {
		throw new UnsupportedOperationException(getTypeName());
	}

	public String stringValue() {
		throw new UnsupportedOperationException(getTypeName());
	}

	public BigDecimal decimalValue() {
		throw new UnsupportedOperationException(getTypeName());
	}

	public Vector2 vector2Value() {
		return new Vector2(floatValue(), 0);
	}

	public Vector2Int vector2IntValue() {
		return new Vector2Int(intValue(), 0);
	}

	public Vector3 vector3Value() {
		return new Vector3(floatValue(), 0, 0);
	}

	public Vector3Int vector3IntValue() {
		return new Vector3Int(intValue(), 0, 0);
	}

	public Vector4 vector4Value() {
		return new Vector4(floatValue(), 0, 0, 0);
	}

	public Quaternion quaternionValue() {
		return new Quaternion(floatValue(), 0, 0, 0);
	}
}
