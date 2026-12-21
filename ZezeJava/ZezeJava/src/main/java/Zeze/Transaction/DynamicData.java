package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

/** DynamicBean 的纯数据形态：按 typeId 持有可替换的内部 Data，用于快照与序列化。 */
public abstract class DynamicData extends Data {
	protected Data data = EmptyBean.Data.instance;
	protected long typeId = EmptyBean.Data.TYPEID;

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
		if (data instanceof DynamicData dynamic)
			data = dynamic.data;
		else if (data == null)
			data = EmptyBean.Data.instance;
		setDataWithSpecialTypeId(specialTypeId(data), data);
	}

	private void setDataWithSpecialTypeId(long specialTypeId, Data data) {
		if (data instanceof DynamicData) // 不允许嵌套放入DynamicData,否则序列化会输出错误的数据流
			data = ((DynamicData)data).data;
		typeId = specialTypeId;
		this.data = data;
	}

	public long getTypeId() {
		return typeId;
	}

	@Override
	public long typeId() {
		return typeId;
	}

	/** 仅映射非空业务值，返回非零编号。 */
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
		setDataWithSpecialTypeId(typeId, data);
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
		return typeId == EmptyBean.Data.TYPEID && data.getClass() == EmptyBean.Data.class;
	}

	@Override
	public void reset() {
		data = EmptyBean.Data.instance;
		typeId = EmptyBean.Data.TYPEID;
	}

	@Override
	public DynamicData copy() {
		var copy = (DynamicData)clone();
		copy.data = data.copy();
		return copy;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteLong(typeId);
		data.encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		var newTypeId = bb.ReadLong();
		var newData = createValue(newTypeId);
		if (newData == null) {
			if (ByteBuffer.IGNORE_INCOMPATIBLE_FIELD) {
				newTypeId = EmptyBean.Data.TYPEID;
				newData = EmptyBean.Data.instance;
			} else
				throw new IllegalStateException("incompatible DynamicData typeId=" + newTypeId);
		}
		newData.decode(bb);
		setDataWithSpecialTypeId(newTypeId, newData);
	}

	@Override
	public int preAllocSize() {
		return 9 + data.preAllocSize(); // [9]typeId
	}

	@Override
	public void preAllocSize(int size) {
		data.preAllocSize(size - 1); // [1]typeId
	}

	@Override
	public int hashCode() {
		return Long.hashCode(typeId) ^ data.hashCode();
	}

	@Override
	public boolean equals(@Nullable Object o) {
		if (o == this)
			return true;
		if (o == null || getClass() != o.getClass())
			return false;
		var that = (DynamicData)o;
		return typeId == that.typeId && data.equals(that.data);
	}
}
