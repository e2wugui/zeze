package Zeze.Transaction;

import java.util.Objects;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Collections.LogBean;
import org.jspecify.annotations.Nullable;

/** DynamicBean 的事务日志与增量编码载荷。 */
public class LogDynamic extends LogBean implements TransactionLog {
	static final int OP_EMPTY = 0;
	static final int OP_REPLACE = 1;
	static final int OP_EDIT = 2;

	private final Bean belong;
	long specialTypeId;
	@Nullable Bean value;
	@Nullable LogBean logBean;

	public LogDynamic(Bean belong, int varId, Bean self) {
		super(varId, Objects.requireNonNull(self));
		this.belong = Objects.requireNonNull(belong);
	}

	@Override
	public final Bean getBelong() {
		return belong;
	}

	public long getSpecialTypeId() {
		return specialTypeId;
	}

	public @Nullable Bean getValue() {
		return value;
	}

	public @Nullable LogBean getLogBean() {
		return logBean;
	}

	@Override
	public int wireType() {
		return IByteBuffer.BYTES;
	}

	@Override
	public boolean isFramedDelta() {
		return true;
	}

	/** Savepoint 存储键，与 DynamicBean 读写查找键一致（集合元素形态走 dynamicLogKey 避免碰撞）。 */
	@Override
	public long getLogKey() {
		var self = getThis();
		if (self instanceof DynamicBean dynamic)
			return dynamic.dynamicLogKey();
		return TransactionLog.super.getLogKey();
	}

	@Override
	public TransactionLog beginSavepoint() {
		var self = getThis();
		assert self != null;
		var dup = new LogDynamic(getBelong(), getVariableId(), self);
		dup.specialTypeId = specialTypeId;
		dup.value = value;
		return dup;
	}

	@Override
	public void endSavepoint(Savepoint currentSp) {
		// 结束保存点，直接覆盖到当前的日志里面即可。
		currentSp.putLog(this);
	}

	@Override
	public boolean addChild(Bean recent, Log vlog) {
		if (logBean == null) {
			var child = (LogBean)vlog;
			if (child.getThis() != ((DynamicBean)recent).bean)
				return true;
			logBean = child;
			return true;
		}
		return false;
	}

	@Override
	public void commit() {
		if (value != null) {
			var self = (DynamicBean)Objects.requireNonNull(getThis());
			self.bean = value;
			self.typeId = specialTypeId;
		}
	}

	void setValue(long typeId, Bean bean) {
		specialTypeId = typeId;
		value = bean;
	}

	@Override
	public void encode(ByteBuffer bb) {
		if (value != null) {
			bb.WriteByte(OP_REPLACE);
			bb.WriteLong(specialTypeId);
			value.encode(bb);
		} else if (logBean != null) {
			var self = (DynamicBean)Objects.requireNonNull(getThis());
			bb.WriteByte(OP_EDIT);
			bb.WriteLong(self.typeId);
			logBean.encode(bb);
		} else {
			bb.WriteByte(OP_EMPTY);
		}
	}
}
