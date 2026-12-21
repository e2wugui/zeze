package Zeze.Transaction.Collections;

import org.jspecify.annotations.Nullable;

/** List 事务和变更日志共用的单次结构操作。 */
public final class ListOp<V> {
	public static final int OP_MODIFY = 0; // op+index+value
	public static final int OP_ADD = 1;    // op+index+value
	public static final int OP_REMOVE = 2; // op+index
	public static final int OP_CLEAR = 3;  // op

	public final int op;
	public final int index;
	public final @Nullable V value;

	ListOp(int op, int index, @Nullable V value) {
		this.op = op;
		this.index = index;
		this.value = value;
	}

	V requireValue() {
		var item = value;
		if (item == null)
			throw new IllegalStateException("list operation " + op + " requires a value at index " + index);
		return item;
	}

	@Override
	public String toString() {
		return "{" + op + ',' + index + ',' + value + '}';
	}
}
