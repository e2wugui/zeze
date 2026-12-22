package Zeze.Transaction;

/** 构造独立的编码样例，或验证父节点对子变更的过滤。 */
public final class ChangeTestSupport {
	private ChangeTestSupport() {
	}

	public static void addField(BeanChange parent, Change field) {
		parent.addChild(EmptyBean.instance, field);
	}

	static boolean attach(BeanChange parent, Bean source, Change child) {
		return parent.addChild(source, child);
	}
}
