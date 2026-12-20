package Zeze.Util;

/** 按名称为 AutoKey 分配互不重叠的号段。 */
@FunctionalInterface
public interface IAutoKeyAgent {
	/** 默认创建独立发号器，需共享同名号段缓存的代理可覆盖此方法。 */
	default AutoKey getAutoKey(String name) {
		return new AutoKey(name, this);
	}

	/**
	 * 由 AutoKey 持锁调用。成功时在当前线程调用 {@link AutoKey#setCurrentAndCount}
	 * 写入实际分配的号段，失败时抛出异常。
	 */
	void allocate(AutoKey autoKey, int pool);
}
