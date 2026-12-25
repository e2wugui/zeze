package Zeze.Transaction.Collections;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Change;
import Zeze.Transaction.TransactionLog;
import org.jspecify.annotations.Nullable;

/** CollOne 的事务日志与增量编码载荷。 */
public class LogOne<V extends Bean> extends BeanChange implements TransactionLog {
	static final int REPLACE_TAG = (1 << IByteBuffer.TAG_SHIFT) | IByteBuffer.BEAN;
	static final int EDIT_TAG = (2 << IByteBuffer.TAG_SHIFT) | IByteBuffer.BEAN;

	private final Bean belong;
	@Nullable V value;
	@Nullable BeanChange beanChange;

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

	public @Nullable BeanChange getBeanChange() {
		return beanChange;
	}

	void setValue(V value) {
		this.value = value;
	}

	@Override
	public TransactionLog beginSavepoint() {
		var self = getSource();
		assert self != null;
		assert value != null;
		return new LogOne<>(getBelong(), getVariableId(), self, value);
	}

	@Override
	protected boolean addChild(Bean recent, Change vlog) {
		if (beanChange == null) {
			var child = (BeanChange)vlog;
			if (child.getSource() != ((CollOne<?>)recent).value)
				return true;
			beanChange = child;
			return true;
		}
		return false;
	}

	@Override
	public void commit() {
		if (value != null) {
			var source = getSource();
			if (!(source instanceof CollOne<?>))
				throw new IllegalStateException("LogOne source must be CollOne: " + source);
			//noinspection unchecked
			((CollOne<V>)source).value = value;
		}
	}

	@Override
	public void encode(ByteBuffer bb) {
		if (value != null) {
			bb.WriteByte(REPLACE_TAG);
			value.encode(bb);
		} else if (beanChange != null) {
			bb.WriteByte(EDIT_TAG);
			beanChange.encode(bb);
		}
		bb.WriteByte(0);
	}

	@Override
	public String toString() {
		return value != null ? value.toString() : "LogOne(beanChange=" + beanChange + ")";
	}
}
