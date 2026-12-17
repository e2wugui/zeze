package Zeze.Transaction.Collections;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Log;
import Zeze.Transaction.Savepoint;
import Zeze.Transaction.TransactionLog;
import org.jspecify.annotations.Nullable;

/** CollOne 的事务日志与增量编码载荷。 */
public class LogOne<V extends Bean> extends LogBean implements TransactionLog {
	static final int OP_EMPTY = 0;
	static final int OP_REPLACE = 1;
	static final int OP_EDIT = 2;

	private final Bean belong;
	@Nullable V value;
	@Nullable LogBean logBean;

	public LogOne(Bean belong, int varId, Bean self, @Nullable V value) {
		super(varId, self);
		this.belong = belong;
		this.value = value;
	}

	LogOne(Bean belong, int varId, CollOne<V> self) {
		super(varId, self);
		this.belong = belong;
	}

	@Override
	public final Bean getBelong() {
		return belong;
	}

	public @Nullable V getValue() {
		return value;
	}

	public @Nullable LogBean getLogBean() {
		return logBean;
	}

	public void setValue(V value) {
		this.value = value;
	}

	@Override
	public int wireType() {
		return IByteBuffer.BYTES;
	}

	@Override
	public boolean isFramedDelta() {
		return true;
	}

	@Override
	public TransactionLog beginSavepoint() {
		var self = getThis();
		assert self != null;
		assert value != null;
		return new LogOne<>(getBelong(), getVariableId(), self, value);
	}

	@Override
	public void endSavepoint(Savepoint currentSp) {
		currentSp.putLog(this);
	}

	@Override
	public boolean addChild(Bean recent, Log vlog) {
		if (logBean == null) {
			var child = (LogBean)vlog;
			if (child.getThis() != ((CollOne<?>)recent).value)
				return true;
			logBean = child;
			return true;
		}
		return false;
	}

	@Override
	public void commit() {
		if (value != null)
			//noinspection DataFlowIssue,unchecked
			((CollOne<V>)getThis()).value = value;
	}

	@Override
	public void encode(ByteBuffer bb) {
		if (value != null) {
			bb.WriteByte(OP_REPLACE);
			value.encode(bb);
		} else if (logBean != null) {
			bb.WriteByte(OP_EDIT);
			logBean.encode(bb);
		} else {
			bb.WriteByte(OP_EMPTY);
		}
	}

	@Override
	public String toString() {
		return value != null ? value.toString() : "LogOne(logBean=" + logBean + ")";
	}
}
