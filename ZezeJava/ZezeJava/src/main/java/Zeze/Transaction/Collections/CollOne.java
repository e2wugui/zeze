package Zeze.Transaction.Collections;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Objects;
import java.util.function.Supplier;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SQLStatement;
import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Record;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.ChangeCaptureMode;
import org.jspecify.annotations.Nullable;

/** 单值 Bean 容器：普通 bean 字段的宿主，受管后修改经 LogOne 记账。 */
public final class CollOne<V extends Bean> extends Collection {
	V value;
	final Supplier<V> valueFactory;

	public CollOne(V value, Supplier<V> valueFactory) {
		this.value = Objects.requireNonNull(value, "value");
		this.valueFactory = Objects.requireNonNull(valueFactory, "valueFactory");
	}

	public V getValue() {
		if (!isManaged())
			return value;

		var txn = Transaction.getCurrent();
		if (txn == null)
			return value;

		//noinspection unchecked,DataFlowIssue
		var log = (LogOne<V>)txn.getLog(parent().objectId() + variableId());
		//noinspection DataFlowIssue
		return log != null ? log.value : value;
	}

	public void setValue(V value) {
		//noinspection ConstantValue
		if (value == null)
			throw new NullPointerException("value");

		if (isManaged()) {
			// 先取写权限再挂接，避免拒绝路径污染输入 Bean 归属。
			//noinspection unchecked,DataFlowIssue
			var log = (LogOne<V>)Transaction.getCurrentVerifyWrite(this)
				.logGetOrAdd(parent().objectId() + variableId(), () -> createLog(ChangeCaptureMode.DELTA));
			value.initRootInfoWithRedo(rootInfo, this);
			log.setValue(value);
		} else
			this.value = value;
	}

	public void assign(CollOne<V> other) {
		//noinspection unchecked
		setValue((V)other.getValue().copy());
	}

	@Override
	public boolean equals(@Nullable Object obj) {
		if (obj == this)
			return true;
		if (obj instanceof CollOne<?> o) {
			return getValue().equals(o.getValue());
		}
		return false;
	}

	@Override
	public int hashCode() {
		return getValue().hashCode();
	}

	@Override
	public BeanChange createChange(@Nullable TransactionLog finalLog) {
		//noinspection DataFlowIssue
		return finalLog != null ? (LogOne<?>)finalLog : new LogOne<>(parent(), variableId(), this);
	}

	@Override
	public void reset() {
		getValue().reset();
	}

	@Override
	public void decode(IByteBuffer bb) {
		getValue().decode(bb);
	}

	@Override
	public void encode(ByteBuffer bb) {
		getValue().encode(bb);
	}

	@Override
	protected void initChildrenRootInfo(Record.RootInfo root) {
		getValue().initRootInfo(root, this);
	}

	@Override
	protected void initChildrenRootInfoWithRedo(Record.RootInfo root) {
		getValue().initRootInfoWithRedo(root, this);
	}

	@Override
	protected void applyDeltaImpl(IByteBuffer bb) {
		int tag = bb.ReadByte();
		switch (tag) {
		case 0:
			return;
		case LogOne.REPLACE_TAG: {
			V next = Objects.requireNonNull(valueFactory.get(), "CollOne valueFactory returned null");
			next.decode(bb);
			next.initRootInfo(rootInfo, this);
			value = next;
			break;
		}
		case LogOne.EDIT_TAG:
			value.applyDelta(bb);
			break;
		default:
			throw new IllegalStateException("unknown CollOne delta tag=" + tag);
		}
		if (bb.ReadByte() != 0)
			throw new IllegalStateException("expected end of CollOne delta");
	}

	@Override
	public CollOne<V> copy() {
		//noinspection unchecked
		return new CollOne<>((V)getValue().copy(), valueFactory);
	}

	@Override
	public String toString() {
		return getValue().toString();
	}

	@Override
	public void encodeSQLStatement(ArrayList<String> parents, SQLStatement st) {
		getValue().encodeSQLStatement(parents, st);
	}

	@Override
	public void decodeResultSet(ArrayList<String> parents, ResultSet rs) throws SQLException {
		getValue().decodeResultSet(parents, rs);
	}

	@Override
	public TransactionLog createLog(ChangeCaptureMode mode) {
		//noinspection DataFlowIssue
		return new LogOne<>(parent(), variableId(), this, value);
	}
}
