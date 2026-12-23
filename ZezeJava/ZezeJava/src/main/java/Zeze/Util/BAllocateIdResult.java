package Zeze.Util;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** AllocateId应答bean：号段起始long与数量。 */
public final class BAllocateIdResult implements Serializable {
	private long startId;
	private int count;

	public long getStartId() {
		return startId;
	}

	public void setStartId(long value) {
		startId = value;
	}

	public int getCount() {
		return count;
	}

	public void setCount(int value) {
		count = value;
	}

	@Override
	public void decode(IByteBuffer bb) {
		startId = bb.ReadLong();
		count = bb.ReadInt();
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteLong(startId);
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
		return "BAllocateIdResult{'" + "',startId=" + startId + ",count=" + count + '}';
	}
}
