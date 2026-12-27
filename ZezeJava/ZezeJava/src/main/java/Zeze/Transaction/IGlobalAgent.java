package Zeze.Transaction;

import Zeze.Net.Binary;
import Zeze.Services.GlobalCacheManagerConst;
import Zeze.Util.Id128;
import org.jetbrains.annotations.Contract;
import org.jspecify.annotations.Nullable;

/**
 * 全局缓存管理代理接口：封装对 GlobalCacheManager 集群的 acquire/reduce 权限协调，
 * 管理多 agent 并提供停机拆除与范式 D 读租约/shareGen 校验。
 */
public interface IGlobalAgent {
	record AcquireResult(long resultCode, int resultState, @Nullable Id128 reducedTid, int shareGen) {
		private static final AcquireResult[] successResults = new AcquireResult[4];

		static {
			for (int i = 0; i < successResults.length; i++)
				successResults[i] = new AcquireResult(0, i, null, 0);
		}

		public AcquireResult(long resultCode, int resultState, @Nullable Id128 reducedTid) {
			this(resultCode, resultState, reducedTid, 0);
		}

		public static AcquireResult getSuccessResult(int state) {
			if (state < 0 || state >= successResults.length)
				throw new IllegalArgumentException("state=" + state + " not in [0," + successResults.length + ")");
			return successResults[state];
		}

		/** 协商已完成。调用方还需核对返回的权限是否满足本次请求。 */
		public boolean isSuccess() {
			return resultCode == 0
					|| (resultState == GlobalCacheManagerConst.StateModify
					&& (resultCode == GlobalCacheManagerConst.AcquireShareAlreadyIsModify
					|| resultCode == GlobalCacheManagerConst.AcquireModifyAlreadyIsModify));
		}
	}

	@Contract("_, _, _, false -> !null")
	@Nullable AcquireResult acquire(Binary gkey, int state, boolean fresh, boolean noWait);

	int getGlobalCacheManagerHashIndex(Binary gkey);

	GlobalAgentBase getAgent(int index);

	int getAgentCount();

	/** 停机拆除：尽力关闭各 agent（单个失败只记日志继续），可重入。 */
	void stop() throws Exception;

	/** 范式 D 热路径读租约门禁（~2ns，无锁）；过期、已污染时立即 halt，停服释放后 fail-closed 抛异常。 */
	default void assertAllLeasesValidOrHalt() {
	}

	/** 仅校验污点与读租约过期（不拦截干净停服 RELEASED），供停服窗口内在途 Reduce 与回滚收尾使用。 */
	default void assertAllLeasesNotTaintedOrExpiredOrHalt() {
		assertAllLeasesValidOrHalt();
	}

	/** 是否已启用范式 D 租约栅栏。 */
	default boolean isAnyLeaseEnabled() {
		return false;
	}

	/** 是否有任一分片租约进入 TAINTED_HALT。 */
	default boolean isAnyLeaseTainted() {
		return false;
	}

	/** 返回全部活跃/排空分片中最早的租约截止单调时间（纳秒）；无活跃租约返回 Long.MAX_VALUE。 */
	default long getMinLeaseDeadlineBootNanos() {
		return Long.MAX_VALUE;
	}

	/** 当前全局 StateShare 世代号（热备切主 RECLAIM 时递增，O(1) 使全部旧 Share 缓存失效）。 */
	default int getShareGen() {
		return 0;
	}

	/** 登记本进程获得的 Modify 锁键（用于热备切主 Modify-Only RECLAIM 重建）。 */
	default void onModifyAcquired(Binary gkey) {
	}

	/** 释放本进程不再持有的 Modify 锁键（仅在 Record 离开 StateModify 且清脏后调用）。 */
	default void onModifyReleased(Binary gkey) {
	}

	/** 停机排空阶段前将活跃租约转为 DRAINING（仍保持心跳与过期熔断）。 */
	default void beginDraining() {
	}

	/** 仅置污点标志（不调用 haltNow），供 {@link Zeze.Application#haltNow} 首行无锁阻断并发读旁路。 */
	default void markSummaryTainted() {
	}

	/** 将全部活跃分片租约标记为 TAINTED_HALT 并立即熔断进程。 */
	default void markAllTaintedAndHalt(String reason) {
		if (getAgentCount() > 0)
			getAgent(0).markTaintedAndHalt(reason);
	}
}
