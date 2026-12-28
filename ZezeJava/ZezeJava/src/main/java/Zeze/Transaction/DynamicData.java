package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

/**
* 不参与事务管理的多态字段。
*
* <p>同一个字段可以持有不同类型的 Data，
* 对当前值的修改和整体替换都直接生效。
*
* <p>与对应的 {@link DynamicBean} 使用相同的类型映射和编码格式，
* 可以相互读写序列化数据。
*
* @see Data
*/
public abstract class DynamicData extends Data {
	protected Data data = EmptyBean.Data.instance;

	/** 生成的字段包装类以自身作为 T，共享 copy 的协变返回实现。 */
	public abstract static class Typed<T extends DynamicData> extends DynamicData {
		@Override
		@SuppressWarnings("unchecked")
		public final T copy() {
			return (T)super.copy();
		}
	}

	protected DynamicData() {
	}

	public Data getData() {
		return data;
	}

	public void setData(@Nullable Data data) {
		var value = data != null ? unwrap(data) : EmptyBean.Data.instance;
		specialTypeId(value); // 在替换前校验目标字段允许的类型。
		this.data = value;
	}

	private static Data unwrap(Data value) {
		return value instanceof DynamicData dynamic ? dynamic.data : value;
	}

	public long getTypeId() {
		return specialTypeId(data);
	}

	@Override
	public long typeId() {
		return getTypeId();
	}

	/** 仅映射非空业务值，返回非零编号。映射必须稳定且无副作用。 */
	protected abstract long toTypeId(Data data);

	/** 仅接收非零编号，未知编号可返回 null。 */
	protected abstract @Nullable Data toData(long typeId);

	public final long specialTypeId(Data value) {
		if (value == EmptyBean.Data.instance)
			return EmptyBean.Data.TYPEID;
		long id = toTypeId(value);
		if (id == EmptyBean.Data.TYPEID)
			throw new IllegalArgumentException("typeId 0 is reserved for EmptyBean.Data");
		return id;
	}

	/** 按字段编号创建值，不替换当前对象。 */
	public final @Nullable Data createValue(long typeId) {
		if (typeId == EmptyBean.Data.TYPEID)
			return EmptyBean.Data.instance;
		var value = toData(typeId);
		if (value == EmptyBean.Data.instance)
			throw new IllegalStateException("nonzero typeId mapped to EmptyBean.Data: " + typeId);
		return value;
	}

	public Data newData(long typeId) {
		var data = createValue(typeId);
		if (data == null)
			throw new IllegalStateException("incompatible DynamicData typeId=" + typeId);
		this.data = unwrap(data);
		return data;
	}

	public void assign(DynamicData other) {
		setData(other.data.copy());
	}

	public void assign(DynamicBean other) {
		setData(other.getBean().toData());
	}

	@Override
	public void assign(Bean bean) {
		assign((DynamicBean)bean);
	}

	@Override
	public DynamicBean toBean() {
		throw new UnsupportedOperationException();
	}

	public boolean isEmpty() {
		return data == EmptyBean.Data.instance;
	}

	@Override
	public void reset() {
		data = EmptyBean.Data.instance;
	}

	@Override
	public DynamicData copy() {
		var copy = (DynamicData)clone();
		copy.data = data.copy();
		return copy;
	}

	@Override
	public void encode(ByteBuffer bb) {
		var value = data;
		bb.WriteLong(specialTypeId(value));
		value.encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		var newTypeId = bb.ReadLong();
		var newData = createValue(newTypeId);
		if (newData == null) {
			if (ByteBuffer.IGNORE_INCOMPATIBLE_FIELD)
				newData = EmptyBean.Data.instance;
			else
				throw new IllegalStateException("incompatible DynamicData typeId=" + newTypeId);
		}
		newData.decode(bb);
		data = unwrap(newData);
	}

	@Override
	public int preAllocSize() {
		var value = data;
		return ByteBuffer.clampPreAllocSize((long)ByteBuffer.WriteLongSize(specialTypeId(value)) + value.preAllocSize());
	}

	@Override
	public void preAllocSize(int size) {
		var value = data;
		value.preAllocSize(size - ByteBuffer.WriteLongSize(specialTypeId(value)));
	}

	@Override
	public int hashCode() {
		var value = data;
		return Long.hashCode(specialTypeId(value)) ^ value.hashCode();
	}

	@Override
	public boolean equals(@Nullable Object o) {
		if (o == this)
			return true;
		if (o == null || getClass() != o.getClass())
			return false;
		var that = (DynamicData)o;
		var left = data;
		var right = that.data;
		return specialTypeId(left) == that.specialTypeId(right) && left.equals(right);
	}
}
