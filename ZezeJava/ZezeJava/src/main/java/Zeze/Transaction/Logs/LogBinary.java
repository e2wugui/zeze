package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Log;
import Zeze.Transaction.TransactionLog;

/** Binary 字段事务日志与增量编码载荷。 */
public class LogBinary extends Log implements TransactionLog {
	private final Bean belong;
	private final VarHandle vh;
	public Binary value;

	public LogBinary(Bean belong, int varId, VarHandle vh, Binary value) {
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

	@Override
	public Binary binaryValue() {
		return value;
	}

	@Override
	public String stringValue() {
		return value.toString(StandardCharsets.UTF_8);
	}

	@Override
	public BigDecimal decimalValue() {
		// 不指定 MathContext，避免 DECIMAL128 静默截断超过 34 位的有效数字。
		return new BigDecimal(stringValue());
	}
}
