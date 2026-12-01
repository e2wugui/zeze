package Zeze.Services;

import java.net.InetAddress;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Config;
import Zeze.Util.Task;
import Zeze.Util.ThreadFactoryWithName;
import harness.Fast;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.Timeout.ThreadMode;

/**
 * 验证 GlobalCacheManagerAsyncServer 的 AsyncLock 执行器绑定与 GlobalCacheManagerPerf 观测目标（类级并行安全）：
 * 1. 无参嵌入模式默认绑定 Task.getCriticalThreadPool()（与业务 ZezeTaskPool 隔离），Perf 同步观测该池；
 * 2. 显式传入 lockExecutor（如独立进程 -threads 池或嵌入专用小池）时，启动/重启均绑定该池，Perf 同步观测该池；
 * 3. GlobalCacheManagerPerf 两参构造（同步/Raft 模式）继续默认观测 Task.getThreadPoolOrNull()。
 */
@Fast
@NullMarked
@Timeout(value = 30, threadMode = ThreadMode.SAME_THREAD)
public class TestGlobalCacheManagerAsyncLockExecutor {

	@Test
	public void testDefaultEmbeddedServerUsesCriticalPoolAndPerfMonitorsIt() throws Exception {
		Task.tryInitThreadPool();
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.start(InetAddress.getLoopbackAddress(), 0, new Config());
		try {
			Assertions.assertSame(Task.getCriticalThreadPool(), gcm.getLockExecutor(),
					"嵌入模式默认 lockExecutor 必须使用 CriticalThreadPool 与 ZezeTaskPool 隔离");
			Assertions.assertNotSame(Task.getThreadPool(), gcm.getLockExecutor());
			var perf = gcm.getPerfOrNull();
			Assertions.assertNotNull(perf);
			Assertions.assertSame(Task.getCriticalThreadPool(), perf.getMonitoredExecutor(),
					"GlobalCacheManagerPerf 必须观测实际生效的 lockExecutor");
		} finally {
			gcm.stop();
		}
	}

	@Test
	public void testExplicitLockExecutorIsUsedAcrossRestartAndMonitoredByPerf() throws Exception {
		Task.tryInitThreadPool();
		var customPool = Executors.newFixedThreadPool(2, new ThreadFactoryWithName("TestGcmCustomLockPool"));
		var gcm = new GlobalCacheManagerAsyncServer(customPool);
		try {
			gcm.start(InetAddress.getLoopbackAddress(), 0, new Config());
			Assertions.assertSame(customPool, gcm.getLockExecutor(),
					"显式传入的 lockExecutor 必须优先于默认 CriticalThreadPool");
			var perf = gcm.getPerfOrNull();
			Assertions.assertNotNull(perf);
			Assertions.assertSame(customPool, perf.getMonitoredExecutor(),
					"GlobalCacheManagerPerf 必须观测显式传入的 lockExecutor");

			// stop 后再次 start 仍保持显式配置的 lockExecutor
			gcm.stop();
			gcm.start(InetAddress.getLoopbackAddress(), 0, new Config());
			Assertions.assertSame(customPool, gcm.getLockExecutor(),
					"重启后应保持显式配置的 lockExecutor");
			var perfAfterRestart = gcm.getPerfOrNull();
			Assertions.assertNotNull(perfAfterRestart);
			Assertions.assertSame(customPool, perfAfterRestart.getMonitoredExecutor());
		} finally {
			gcm.stop();
			customPool.shutdownNow();
		}
	}

	@Test
	public void testTwoArgPerfDefaultsToTaskThreadPool() {
		Task.tryInitThreadPool();
		var perf = new GlobalCacheManagerPerf("test-default", new AtomicLong());
		try {
			Assertions.assertSame(Task.getThreadPoolOrNull(), perf.getMonitoredExecutor(),
					"两参 GlobalCacheManagerPerf 应保持观测默认 ZezeTaskPool");
		} finally {
			perf.close();
		}
	}
}
