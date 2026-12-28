package Zeze.Raft.RocksRaft;

/**
 * RocksRaft 容器 Bean 的基类（CollList/CollSet/CollMap 等集合的公共父类）。
 */
public abstract class Collection extends Bean {
	private transient final int variableId;

	protected Collection() {
		this(0);
	}

	protected Collection(int variableId) {
		if (variableId < 0 || variableId > MAX_VARIABLE_ID)
			throw new IllegalArgumentException("invalid variableId=" + variableId);
		this.variableId = variableId;
	}

	public final int variableId() {
		return variableId;
	}

	@Override
	public abstract LogBean createLogBean();
}
