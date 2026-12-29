package Zeze.Transaction;

import java.util.Objects;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

/** DynamicBean 的事务日志与增量编码载荷。 */
public class LogDynamic extends BeanChange implements TransactionLog {
	static final int REPLACE_TAG = (1 << IByteBuffer.TAG_SHIFT) | IByteBuffer.DYNAMIC;
	static final int EDIT_TAG = (2 << IByteBuffer.TAG_SHIFT) | IByteBuffer.DYNAMIC;

	private final Bean belong;
	@Nullable Bean value;
	@Nullable BeanChange beanChange;

	public LogDynamic(Bean belong, int varId, Bean self) {
		super(varId, Objects.requireNonNull(self));
		this.belong = Objects.requireNonNull(belong);
	}

	@Override
	public final Bean getBelong() {
		return belong;
	}

	private DynamicBean requireSourceBean() {
		if (!(getSource() instanceof DynamicBean self))
			throw new IllegalStateException("LogDynamic source must be DynamicBean: " + getSource());
		return self;
	}

	public long getSpecialTypeId() {
		return value != null ? requireSourceBean().specialTypeId(value) : 0;
	}

	public @Nullable Bean getValue() {
		if (value instanceof UnknownDynamicValue raw)
			throw raw.exception();
		return value;
	}

	public @Nullable BeanChange getBeanChange() {
		return beanChange;
	}

	/** Savepoint 存储键，与 DynamicBean 读写查找键一致（集合元素形态走 dynamicLogKey 避免碰撞）。 */
	@Override
	public long getLogKey() {
		var self = getSource();
		if (self instanceof DynamicBean dynamic)
			return dynamic.dynamicLogKey();
		return TransactionLog.super.getLogKey();
	}

	@Override
	public TransactionLog beginSavepoint() {
		var dup = new LogDynamic(getBelong(), getVariableId(), requireSourceBean());
		dup.value = value;
		return dup;
	}

	@Override
	public void endSavepoint(Savepoint currentSp) {
		// 结束保存点，直接覆盖到当前的日志里面即可。
		currentSp.putLog(this);
	}

	@Override
	protected boolean addChild(Bean recent, Change vlog) {
		if (beanChange == null) {
			var child = (BeanChange)vlog;
			if (child.getSource() != ((DynamicBean)recent).bean)
				return true;
			beanChange = child;
			return true;
		}
		return false;
	}

	@Override
	public void commit() {
		if (value != null) {
			var self = requireSourceBean();
			self.bean = value;
		}
	}

	void setValue(Bean bean) {
		value = bean;
	}

	@Override
	public void encode(ByteBuffer bb) {
		if (value != null) {
			bb.WriteByte(REPLACE_TAG);
			bb.WriteLong(getSpecialTypeId());
			value.encode(bb);
		} else if (beanChange != null) {
			var self = requireSourceBean();
			var childSource = beanChange.getSource();
			if (childSource == null)
				throw new IllegalStateException("LogDynamic beanChange missing source");
			bb.WriteByte(EDIT_TAG);
			// 编辑针对收集时的子对象，宿主此时可能已经被替换。
			bb.WriteLong(self.specialTypeId(childSource));
			beanChange.encode(bb);
		}
		bb.WriteByte(0);
	}
}
