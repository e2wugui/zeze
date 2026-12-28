package Zeze.Transaction;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

/**
 * 不含业务字段的 Bean，用于表示动态字段的空值或协议中的空参数、空结果。
 *
 * <p>{@link DynamicBean} 用独立的 EmptyBean 实例表示空值，
 * 因此即使字段为空，{@link DynamicBean#getBean()} 也不会返回 {@code null}。
 * {@link DynamicData} 用 {@link EmptyBean.Data#instance} 表示空值。
 * 两者都用类型编号 0 编码空值。
 */
public class EmptyBean extends Bean {
	/** 供协议和 RPC 共享的空值，不能挂接到受管对象树中。 */
	public static final EmptyBean instance = new EmptyBean() {
		@Override
		protected void initChildrenRootInfo(Record.RootInfo root) {
			resetRootInfo();
			throw new UnsupportedOperationException();
		}

		@Override
		protected void initChildrenRootInfoWithRedo(Record.RootInfo root) {
			resetRootInfo();
			throw new UnsupportedOperationException();
		}
	};

	@Override
	public void decode(IByteBuffer bb) {
		bb.SkipUnknownField(ByteBuffer.BEAN);
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteByte(0);
	}

	@Override
	public EmptyBean copy() {
		return new EmptyBean();
	}

	@Override
	public void assign(Zeze.Transaction.Data data) {
	}

	@Override
	public Data toData() {
		return Data.instance;
	}

	public static final long TYPEID = 0; // 用0，而不是Bean.Hash("")。

	@Override
	public long typeId() {
		return TYPEID;
	}

	@Override
	public String toString() {
		return "()";
	}

	@Override
	public int preAllocSize() {
		return 1;
	}

	@Override
	public int hashCode() {
		return 0;
	}

	@Override
	public boolean equals(@Nullable Object obj) {
		return obj != null && getClass() == obj.getClass();
	}

	/** 空值的纯数据表示，无状态，可安全共享。 */
	public static class Data extends Zeze.Transaction.Data {
		public static final Data instance = new Data();

		// 没有状态,所以可以安全共享使用instance,不公开构造了
		private Data() {
		}

		@Override
		public void decode(IByteBuffer bb) {
			bb.SkipUnknownField(ByteBuffer.BEAN);
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteByte(0);
		}

		@Override
		public void reset() {
		}

		@Override
		public Data copy() {
			return this; // EmptyBean.Data没有任何状态,返回相同实例是安全的
		}

		@Override
		public void assign(Bean b) {
		}

		@Override
		public EmptyBean toBean() {
			return new EmptyBean();
		}

		// 必须和EmptyBean.TYPEID一样。
		public static final long TYPEID = 0;

		@Override
		public long typeId() {
			return TYPEID;
		}

		@Override
		public String toString() {
			return "()";
		}

		@Override
		public int preAllocSize() {
			return 1;
		}

		@Override
		public int hashCode() {
			return 0;
		}

		@Override
		public boolean equals(@Nullable Object obj) {
			return obj != null && getClass() == obj.getClass();
		}
	}
}
