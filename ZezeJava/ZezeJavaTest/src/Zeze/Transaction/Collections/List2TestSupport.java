package Zeze.Transaction.Collections;

import java.util.List;

import Zeze.Transaction.Bean;

/** Structural wire fixtures use the public ListOp values, rather than mutating a payload as a transaction. */
public final class List2TestSupport {
	private List2TestSupport() {
	}

	public static <V extends Bean> List<ListOp<V>> addOperation(int index, V value) {
		return List.of(new ListOp<>(ListOp.OP_ADD, index, value));
	}

	public static <V extends Bean> List<ListOp<V>> clearOperation() {
		return List.of(new ListOp<>(ListOp.OP_CLEAR, 0, null));
	}
}
