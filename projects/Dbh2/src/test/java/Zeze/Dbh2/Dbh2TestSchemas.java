package Zeze.Dbh2;

/** Dbh2 测试使用内置持久化表，没有额外的 Dynamic 候选。 */
public final class Dbh2TestSchemas {
	static {
		Zeze.Metadata.Schema.builder().build();
	}

	public static void initialize() {
	}
}
