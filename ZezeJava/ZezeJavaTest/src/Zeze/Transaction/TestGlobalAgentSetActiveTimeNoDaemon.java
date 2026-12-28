package Zeze.Transaction;

import Zeze.Application;
import Zeze.Config;
import Zeze.Util.BootClock;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 停机或未启动窗口内 {@link AchillesHeelDaemon} 缺席时，{@link GlobalAgentBase#initialize} 与
 * {@link GlobalAgentBase#renewLeaseLocked} 不得对空 daemon 解引用抛 NPE。
 */
@Fast
public class TestGlobalAgentSetActiveTimeNoDaemon {

	@Test
	public void testInitializeAndRenewWithoutDaemonDoesNotThrow() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setNoDatabase(true);
		var app = new Application("TestNoDaemon", conf);
		Assertions.assertNull(app.getAchillesHeelDaemon(), "未启动的Application不得有daemon");

		var agentBase = new GlobalAgentBase(app) {
			@Override
			public void keepAlive() {
			}
		};

		long nowBoot = BootClock.bootTimeNanos();
		agentBase.initBoundLeaseLocked(1L, "default", 30_000, 64, nowBoot);
		agentBase.initialize(100, 100, 60_000);
		agentBase.renewLeaseLocked(nowBoot + 1_000_000L);
		Assertions.assertEquals(nowBoot + 1_000_000L, agentBase.getLastConfirmedSendBootNanos());
	}
}
