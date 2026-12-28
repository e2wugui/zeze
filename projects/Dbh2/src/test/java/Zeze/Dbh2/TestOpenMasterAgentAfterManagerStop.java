package Zeze.Dbh2;

import harness.Extra;
import java.nio.file.Path;
import Zeze.Config;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 管理器停止后必须拒绝新建MasterAgent（对齐openBucket的stopped门禁）：
 * stop()持管理器锁清理全部MasterAgent后本类不可重启，此后openMasterAgent若不加门禁，
 * 会在锁外构造并登记一个无人回收的MasterAgent（连接器+自动重连常驻直至进程退出）。
 * stop 后不得重新绑定 Master 或分配事务 ID。
 */
@Fast
@Extra
public class TestOpenMasterAgentAfterManagerStop {

	@Test
	public void testOpenMasterAgentRejectedAfterStop(@TempDir Path tempDir) throws Exception {
		var manager = new Dbh2AgentManager(Config.load(Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir).toString()));
		try {
			manager.stop();

			Assertions.assertThrows(IllegalStateException.class,
					() -> manager.openMasterAgent("127.0.0.1_1"),
					"stopped 管理器的 openMasterAgent 必须立即拒绝");

			var master = Dbh2AgentManager.class.getDeclaredField("master");
			master.setAccessible(true);
			Assertions.assertNull(master.get(manager));
		} finally {
			manager.stop();
		}
	}
}
