package Zeze.Transaction;

/** 供缓存基准在完整遍历后主动推进一次真实的清理周期。 */
public final class CacheThrashingSupport {
	private CacheThrashingSupport() {
	}

	public static void flushAndEvict(TableX<?, ?> table) throws Exception {
		table.getZeze().checkpointRun();
		var cache = table.requireCache();
		cache.onTimerNewHot();
		cache.cleanNow();
	}
}
