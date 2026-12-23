package Zeze.Util;

import org.jspecify.annotations.Nullable;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** AllocateId请求bean：全局名与申请数量。 */
public final class BAllocateIdArgument implements Serializable {
	private @Nullable String name;
	private int count;

	public @Nullable String getName() {
		return name;
	}

	public void setName(@Nullable String value) {
		name = value;
	}

	public int getCount() {
		return count;
	}

	public void setCount(int value) {
		count = value;
	}

	@Override
	public void decode(IByteBuffer bb) {
		name = bb.ReadString();
		count = bb.ReadInt();
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteString(name);
		bb.WriteInt(count);
	}

	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

	@Override
	public int preAllocSize() {
		return _PRE_ALLOC_SIZE_.get();
	}

	@Override
	public void preAllocSize(int size) {
		_PRE_ALLOC_SIZE_.record(size);
	}

	@Override
	public String toString() {
		return "BAllocateIdArgument{name='" + name + "',count=" + count + '}';
	}
}
