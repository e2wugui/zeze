package Zeze.Dbh2;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.Master.BCommitServerInfo;
import Zeze.Builtin.Dbh2.Master.BCommitServerList;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Net.AsyncSocket;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Fast
public class TestMasterReconnectOrdering {
	private static BCommitServerList.Data list(long version, int port) {
		var list = new BCommitServerList.Data();
		list.setVersion(version);
		list.getServers().add(new BCommitServerInfo.Data("localhost", port, false));
		return list;
	}

	@Test
	@Timeout(15)
	void oldPushCannotOverwriteNewSessionVersion() throws Exception {
		Task.tryInitThreadPool();
		var manager = new Dbh2AgentManager(new Config());
		var agent = mock(MasterAgent.class);
		var old = mock(AsyncSocket.class);
		var fresh = mock(AsyncSocket.class);
		when(old.getSessionId()).thenReturn(1L);
		when(fresh.getSessionId()).thenReturn(2L);
		var release = new CountDownLatch(1);
		try {
			assertTrue(manager.bindMasterSocket(agent, old));
			var paused = new CountDownLatch(1);
			when(old.isClosed()).thenAnswer(call -> {
				paused.countDown();
				assertTrue(release.await(5, TimeUnit.SECONDS));
				return false;
			});
			var push = new FutureTask<Void>(() -> {
				manager.onMasterCommitServers(old, list(90, 22001));
				return null;
			});
			Thread.startVirtualThread(push);
			assertTrue(paused.await(3, TimeUnit.SECONDS));
			var connect = new FutureTask<>(() -> manager.bindMasterSocket(agent, fresh));
			var thread = Thread.startVirtualThread(connect);
			try {
				while (!manager.hasQueuedThread(thread) && !connect.isDone())
					Thread.sleep(1);
				assertFalse(connect.isDone());
			} finally {
				release.countDown();
			}
			push.get(5, TimeUnit.SECONDS);
			assertTrue(connect.get(5, TimeUnit.SECONDS));
			manager.onMasterCommitServers(fresh, list(1, 22002));
			manager.onMasterCommitServers(old, list(91, 22003));
			assertEquals(22002, manager.getCommitServers().get(0).getValue().intValue());
		} finally {
			release.countDown();
			manager.stop();
		}
	}
}
