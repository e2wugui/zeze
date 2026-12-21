package Zeze.Transaction.Logs;

import java.lang.invoke.VarHandle;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;

/** String 字段事务日志与增量编码载荷（支持暂存 JSON 对象）。 */
public final class LogString extends FieldLog {
	private final Object value;

	public LogString(Bean belong, int varId, VarHandle vh, Object value) {
		super(belong, varId, vh);
		this.value = value;
	}

	@Override
	public void commit() {
		vh.set(getBelong(), stringValue());
	}

	@Override
	public int wireType() {
		return IByteBuffer.BYTES;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteString(stringValue());
	}

	@Override
	public String toString() {
		return String.valueOf(value);
	}

	/** 普通 getter、提交和增量编码均读取当前文本。 */
	public String stringValue() {
		return value.toString();
	}

	/** JSON 属性访问器需要复用事务中暂存的对象。 */
	public Object getValue() {
		return value;
	}
}
