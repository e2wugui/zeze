package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Collections.CollOne;
import Zeze.Transaction.Collections.Collection;
import Zeze.Transaction.Collections.LogBean;
import org.jspecify.annotations.Nullable;

/** 动态类型 Bean 基类：运行时按 typeId 持有可替换的内部 bean，替换以 LogDynamic 日志参与事务与序列化。 */
public abstract class DynamicBean extends Bean implements DynamicBeanReadOnly {
	private static final int VALUE_VARIABLE_ID = 1;

	Bean bean;
	private transient @Nullable Object mapKey;

	/** 生成的字段包装类以自身作为 T，共享 copy 的协变返回实现。 */
	public abstract static class Typed<T extends DynamicBean> extends DynamicBean {
		protected Typed(int variableId) {
			super(variableId);
		}

		protected Typed(int variableId, Bean value) {
			super(variableId, value);
		}

		@Override
		@SuppressWarnings("unchecked")
		public final T copy() {
			return (T)super.copy();
		}
	}

	protected DynamicBean(int variableId) {
		this(variableId, new EmptyBean());
	}

	private DynamicBean(int variableId, Bean value) {
		super(variableId);
		bean = value;
	}

	/** 字段级编码映射必须稳定、无副作用，且与 toBean 对合法编号互逆。 */
	public abstract long toTypeId(Bean bean);

	// 未知 typeId 时返回 null（生成侧工厂兜底），调用方须判空或走 newBean 的兜底路径。
	public abstract @Nullable Bean toBean(long typeId);

	protected abstract DynamicBean createEmpty();

	@Override
	public Bean getBean() {
		if (!isManaged())
			return bean;
		var txn = Transaction.getCurrentVerifyRead(this);
		if (txn == null)
			return bean;
		var log = (LogDynamic)txn.getLog(dynamicLogKey());
		var replacement = log != null ? log.value : null;
		return replacement != null ? replacement : bean;
	}

	public void setBean(@Nullable Bean bean) {
		if (bean == null)
			bean = new EmptyBean();
		bean = unwrap(bean);
		toTypeId(bean); // 在挂接和写日志前校验字段允许的类型。
		replace(bean);
	}

	static Bean unwrap(Bean bean) {
		if (bean instanceof DynamicBean) // 不允许嵌套放入DynamicBean,否则序列化会输出错误的数据流
			bean = ((DynamicBean)bean).getBean();
		if (bean instanceof Collection) {
			if (bean instanceof CollOne)
				bean = ((CollOne<?>)bean).getValue();
			else
				throw new IllegalStateException("can not set Collection Bean into DynamicBean");
		}
		return bean;
	}

	private void replace(Bean bean) {
		if (!isManaged()) {
			this.bean = bean;
			return;
		}
		// 先校验宿主和写权限，避免失败时把新值留在受管状态。
		var parent = requireLogParent();
		var txn = Transaction.getCurrentVerifyWrite(this);
		bean.initRootInfoWithRedo(rootInfo, this);
		//noinspection deprecation
		bean.variableId(VALUE_VARIABLE_ID);
		var log = (LogDynamic)txn.logGetOrAdd(dynamicLogKey(parent), () -> new LogDynamic(parent, variableId(), this));
		log.setValue(bean);
	}

	@Override
	public long getTypeId() {
		return specialTypeId(getBean());
	}

	/** 对已读取的字段值编码，构造和 reset 的空占位值无需调用手写业务映射。 */
	public final long specialTypeId(Bean value) {
		return value.getClass() == EmptyBean.class ? EmptyBean.TYPEID : toTypeId(value);
	}

	long dynamicLogKey() {
		return dynamicLogKey(requireLogParent());
	}

	private long dynamicLogKey(Bean parent) {
		// 同一集合的元素共享宿主和字段号，用自身 objectId 的零号槽避免碰撞。
		return parent instanceof Collection ? objectId() : parent.objectId() + variableId();
	}

	private Bean requireLogParent() {
		var parent = parent();
		if (parent == null)
			throw new IllegalStateException("DynamicBean has no parent for its transaction log");
		return parent;
	}

	@Override
	public long typeId() {
		return getTypeId();
	}

	private @Nullable Bean createValue(long typeId) {
		var value = toBean(typeId);
		if (typeId == EmptyBean.TYPEID && value != null && !(value instanceof EmptyBean))
			toTypeId(value); // 旧 BEAN 载荷没有类型号，仍须立即校验工厂选出的默认类型。
		return value;
	}

	public Bean newBean(long typeId) {
		var bean = createValue(typeId);
		if (bean == null) {
			if (typeId == EmptyBean.TYPEID)
				bean = new EmptyBean();
			else
				throw new IllegalStateException("incompatible DynamicBean typeId=" + typeId);
		}
		replace(unwrap(bean));
		return bean;
	}

	public void assign(DynamicBean other) {
		setBean(other.getBean().copy());
	}

	public void assign(DynamicData other) {
		setBean(other.getData().toBean());
	}

	@Override
	public void assign(Data data) {
		assign((DynamicData)data);
	}

	public boolean isEmpty() {
		return getBean().getClass() == EmptyBean.class;
	}

	@Override
	public void reset() {
		replace(new EmptyBean());
	}

	@Override
	public boolean negativeCheck() {
		return getBean().negativeCheck();
	}

	@Override
	public DynamicBean copy() {
		return createCopy(getBean().copy());
	}

	/** 手写子类继续使用原有空包装器工厂，生成类可直接初始化副本。 */
	protected DynamicBean createCopy(Bean value) {
		var copy = createEmpty();
		copy.bean = value;
		return copy;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var value = getBean();
		bb.WriteLong(specialTypeId(value));
		value.encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		// 受管值的替换由 replace 写入事务日志。
		var newTypeId = bb.ReadLong();
		var newBean = createValue(newTypeId);
		if (newBean == null) {
			if (ByteBuffer.IGNORE_INCOMPATIBLE_FIELD || newTypeId == EmptyBean.TYPEID) {
				newBean = new EmptyBean();
			} else
				throw new IllegalStateException("incompatible DynamicBean typeId=" + newTypeId);
		}
		newBean.decode(bb);
		replace(unwrap(newBean));
	}

	@Override
	public int preAllocSize() {
		return 9 + getBean().preAllocSize(); // [9]typeId
	}

	@Override
	public void preAllocSize(int size) {
		getBean().preAllocSize(size - 1); // [1]typeId
	}

	@Override
	protected void initChildrenRootInfo(Record.RootInfo root) {
		bean.initRootInfo(root, this);
	}

	@Override
	protected void initChildrenRootInfoWithRedo(Record.RootInfo root) {
		bean.initRootInfoWithRedo(root, this);
	}

	@Override
	public @Nullable Object mapKey() {
		return mapKey;
	}

	@Override
	public void mapKey(Object mapKey) {
		this.mapKey = mapKey;
	}

	@Override
	public void applyDelta(IByteBuffer bb) {
		int tag = bb.ReadByte();
		switch (tag) {
		case 0:
			return;
		case LogDynamic.REPLACE_TAG: {
			long newTypeId = bb.ReadLong();
			var newBean = toBean(newTypeId);
			if (newBean == null && newTypeId == EmptyBean.TYPEID)
				newBean = new EmptyBean();
			if (newBean == null)
				throw new IllegalStateException("unknown dynamic value typeId=" + newTypeId);
			newBean = unwrap(newBean);
			newBean.decode(bb);
			// 回放与写入使用相同的父 Bean 和内部字段号。
			newBean.initRootInfo(rootInfo, this);
			//noinspection deprecation
			newBean.variableId(VALUE_VARIABLE_ID);
			bean = newBean;
			break;
		}
		case LogDynamic.EDIT_TAG: {
			long expectedTypeId = bb.ReadLong();
			long typeId = specialTypeId(bean);
			if (typeId != expectedTypeId)
				throw new IllegalStateException("dynamic edit typeId mismatch: target=" + typeId
						+ ", delta=" + expectedTypeId);
			bean.applyDelta(bb);
			break;
		}
		default:
			throw new IllegalStateException("unknown DynamicBean delta tag=" + tag);
		}
		if (bb.ReadByte() != 0)
			throw new IllegalStateException("expected end of DynamicBean delta");
	}

	@Override
	public LogBean createLogBean(@Nullable TransactionLog finalLog) {
		return finalLog != null ? (LogDynamic)finalLog : new LogDynamic(requireLogParent(), variableId(), this);
	}

	@Override
	public int hashCode() {
		var value = getBean();
		return Long.hashCode(specialTypeId(value)) ^ value.hashCode();
	}

	@Override
	public boolean equals(@Nullable Object o) {
		if (o == this)
			return true;
		if (o == null || getClass() != o.getClass())
			return false;
		var that = (DynamicBean)o;
		var left = getBean();
		var right = that.getBean();
		return specialTypeId(left) == that.specialTypeId(right) && left.equals(right);
	}

	@Override
	public long changeLogKey() {
		return dynamicLogKey();
	}
}
