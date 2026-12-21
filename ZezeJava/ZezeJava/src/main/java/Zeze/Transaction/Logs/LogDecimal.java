package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;
import java.math.BigDecimal;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;

/** BigDecimal 字段事务日志与增量编码载荷。 */
public final class LogDecimal extends FieldLog {
	public final BigDecimal value;

	public LogDecimal(Bean belong, int varId, VarHandle vh, BigDecimal value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), value);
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
}
