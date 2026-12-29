package Zeze.Transaction;

public final class UnknownDynamicTypeException extends IllegalStateException {
	public UnknownDynamicTypeException(String name, long id) {
		super("Unknown dynamic " + name + " typeId=" + id);
	}
}
