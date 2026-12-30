package Zeze.Transaction;


/** 表遍历回调接口（原始字节键值）：handle 返回 true 继续遍历、false 中断。 */
@FunctionalInterface
public interface TableWalkHandleRaw {
	/**
	 * {@code key} 和 {@code value} 数组只读，回调期间及返回后均不得修改。如需修改，请先复制数组。
	 * 遍历器可能直接使用 {@code key} 作为分页游标，即使本次回调返回 {@code false} 也可能如此。
	 */
	boolean handle(byte [] key, byte [] value) throws Exception;
}
