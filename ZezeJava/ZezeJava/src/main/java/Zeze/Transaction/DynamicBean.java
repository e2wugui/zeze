package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Metadata.DynamicRegistry;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Collections.CollOne;
import Zeze.Transaction.Collections.Collection;
import Zeze.Transaction.Collections.MapValueBean;
import org.jspecify.annotations.Nullable;

/**
* 支持事务管理的多态字段。
*
* <p>同一个字段可以持有不同类型的 Bean。
* 既可以修改当前 Bean 的内容，也可以将其整体替换为另一种类型的 Bean。
* 字段受管后，这两种修改都随事务提交或回滚。
*
* <p>每个动态字段定义自己的类型映射。
* 序列化时写入类型编号和对象内容，反序列化时根据类型编号
* 创建对应类型的 Bean。编号 0 表示空值。
*
* @see DynamicData
*/
public abstract class DynamicBean extends MapValueBean implements DynamicBeanReadOnly {
	private transient final int variableId;
	Bean bean;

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

	/** 仅供 createCopy 使用，value 已由 copy 深拷贝。 */
	protected DynamicBean(int variableId, Bean value) {
		if (variableId < 0 || variableId > MAX_VARIABLE_ID)
			throw new IllegalArgumentException("invalid variableId=" + variableId);
		this.variableId = variableId;
		bean = value;
	}

	public final int variableId() {
		return variableId;
	}

	/** 生成的具名字段共享模块定义，手写映射可覆盖下方两个转换方法。 */
	protected @Nullable DynamicRegistry registry() {
		return null;
	}

	protected long toTypeId(Bean bean) {
		return java.util.Objects.requireNonNull(registry()).id(bean);
	}

	/** 仅接收非零编号，未知编号可返回 null。 */
	protected @Nullable Bean toBean(long typeId) {
		return java.util.Objects.requireNonNull(registry()).create(typeId);
	}

	@Override
	public Bean getBean() {
		var value = currentValue();
		if (value instanceof UnknownDynamicValue raw)
			throw raw.exception();
		return value;
	}

	@Override
	public final boolean isUnknown() {
		return currentValue() instanceof UnknownDynamicValue;
	}

	final Bean currentValue() {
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
		if (bean instanceof UnknownDynamicValue)
			throw new IllegalArgumentException("Cannot inject unknown dynamic");
		specialTypeId(bean); // 在挂接和写日志前校验字段允许的类型。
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
		var log = (LogDynamic)txn.logGetOrAdd(dynamicLogKey(parent), () -> new LogDynamic(parent, variableId(), this));
		log.setValue(bean);
	}

	@Override
	public long getTypeId() {
		return specialTypeId(currentValue());
	}

	/** 对已读取的字段值编码，构造和 reset 的空占位值无需调用手写业务映射。 */
	public final long specialTypeId(Bean value) {
		if (value.getClass() == EmptyBean.class)
			return EmptyBean.TYPEID;
		if (value instanceof UnknownDynamicValue)
			return value.typeId();
		long id = toTypeId(value);
		if (id == EmptyBean.TYPEID)
			throw new IllegalArgumentException("typeId 0 is reserved for EmptyBean");
		return id;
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

	/** 按字段编号创建值，不替换当前对象。 */
	public final @Nullable Bean createValue(long typeId) {
		if (typeId == EmptyBean.TYPEID)
			return new EmptyBean();
		var value = toBean(typeId);
		if (value != null && value.getClass() == EmptyBean.class)
			throw new IllegalStateException("nonzero typeId mapped to EmptyBean: " + typeId);
		return value;
	}

	private Bean readValue(long id, IByteBuffer bb) {
		var value = createValue(id);
		if (value == null) {
			var def = registry();
			if (def != null)
				return UnknownDynamicValue.read(def, id, bb);
			if (!ByteBuffer.IGNORE_INCOMPATIBLE_FIELD)
				throw new IllegalStateException("incompatible DynamicBean typeId=" + id);
			value = new EmptyBean();
		}
		value.decode(bb);
		return unwrap(value);
	}

	public Bean newBean(long typeId) {
		var bean = createValue(typeId);
		if (bean == null)
			throw new IllegalStateException("incompatible DynamicBean typeId=" + typeId);
		replace(unwrap(bean));
		return bean;
	}

	public void assign(DynamicBean other) {
		var value = other.currentValue();
		if (value instanceof UnknownDynamicValue raw)
			replace(raw.copyFor(registry()));
		else
			setBean(value.copy());
	}

	public void assign(DynamicData other) {
		if (other.unknown != null)
			replace(other.unknown.copyFor(registry()));
		else
			setBean(other.getData().toBean());
	}

	@Override
	public void assign(Data data) {
		assign((DynamicData)data);
	}

	public boolean isEmpty() {
		return currentValue().getClass() == EmptyBean.class;
	}

	@Override
	public void reset() {
		replace(new EmptyBean());
	}

	@Override
	public boolean negativeCheck() {
		return currentValue().negativeCheck();
	}

	@Override
	public DynamicBean copy() {
		return createCopy(currentValue().copy());
	}

	/** 用已深拷贝的 value 创建同一字段类型的新包装器。 */
	protected abstract DynamicBean createCopy(Bean value);

	@Override
	public void encode(ByteBuffer bb) {
		var value = currentValue();
		bb.WriteLong(specialTypeId(value));
		value.encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		// 受管值的替换由 replace 写入事务日志。
		replace(readValue(bb.ReadLong(), bb));
	}

	@Override
	public int preAllocSize() {
		var value = currentValue();
		return ByteBuffer.clampPreAllocSize((long)ByteBuffer.WriteLongSize(specialTypeId(value)) + value.preAllocSize());
	}

	@Override
	public void preAllocSize(int size) {
		var value = currentValue();
		value.preAllocSize(size - ByteBuffer.WriteLongSize(specialTypeId(value)));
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
	protected void applyDeltaImpl(IByteBuffer bb) {
		int tag = bb.ReadByte();
		switch (tag) {
		case 0:
			return;
		case LogDynamic.REPLACE_TAG: {
			var newBean = readValue(bb.ReadLong(), bb);
			if (bb.ReadByte() != 0)
				throw new IllegalStateException("expected end of DynamicBean delta");
			newBean.initRootInfo(rootInfo, this);
			bean = newBean;
			return;
		}
		case LogDynamic.EDIT_TAG: {
			long expectedTypeId = bb.ReadLong();
			long typeId = specialTypeId(bean);
			if (typeId != expectedTypeId)
				throw new IllegalStateException("dynamic edit typeId mismatch: target=" + typeId
						+ ", delta=" + expectedTypeId);
			if (bean instanceof UnknownDynamicValue raw)
				throw raw.exception();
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
	public BeanChange createChange(@Nullable TransactionLog finalLog) {
		return finalLog != null ? (LogDynamic)finalLog : new LogDynamic(requireLogParent(), variableId(), this);
	}

	@Override
	public void buildString(StringBuilder sb, int level) {
		currentValue().buildString(sb, level);
	}

	@Override
	public int hashCode() {
		var value = currentValue();
		return Long.hashCode(specialTypeId(value)) ^ value.hashCode();
	}

	@Override
	public boolean equals(@Nullable Object o) {
		if (o == this)
			return true;
		if (o == null || getClass() != o.getClass())
			return false;
		var that = (DynamicBean)o;
		var left = currentValue();
		var right = that.currentValue();
		return specialTypeId(left) == that.specialTypeId(right) && left.equals(right);
	}

	@Override
	public long changeLogKey() {
		return dynamicLogKey();
	}
}
