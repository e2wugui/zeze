package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;
import java.math.BigDecimal;

import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Log;
import Zeze.Transaction.TransactionLog;

/** String 字段事务日志与增量编码载荷（支持暂存 JSON 对象）。 */
public class LogString extends Log implements TransactionLog {
	private final Bean belong;
	private final VarHandle vh;
	private Object value;

	public LogString(Bean belong, int varId, VarHandle vh, Object value) {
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
		vh.set(belong, stringValue());
	}

	@Override
	public int wireType() {
		return IByteBuffer.BYTES;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteString(value.toString());
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}

	@Override
	public Binary binaryValue() {
		return new Binary(value.toString());
	}

	@Override
	public String stringValue() {
		return value.toString();
	}

	public Object getValue() {
		return value;
	}

	@Override
	public BigDecimal decimalValue() {
		// 不指定 MathContext，避免 DECIMAL128 静默截断超过 34 位的有效数字。
		return new BigDecimal(value.toString());
	}
}
