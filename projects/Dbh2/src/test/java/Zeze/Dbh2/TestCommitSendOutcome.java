package Zeze.Dbh2;

import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Commit.Commit;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Util.Task;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@harness.Fast
public class TestCommitSendOutcome {
	@Test
	void acceptedRequestThenSendThrowsMustNotFailOver() throws Exception {
		Task.tryInitThreadPool();
		var service = new CommitAgent.Service(new Config());
		try {
			var socket = mock(AsyncSocket.class, withSettings().useConstructor(service));
			when(socket.getService()).thenReturn(service);
			var failure = new IllegalStateException("post-send accounting failed");
			when(socket.Send(any(Commit.class))).thenAnswer(call -> {
				Commit rpc = call.getArgument(0);
				// 模拟发送尚未返回时对端已经确认成功，随后发送端统计抛错。
				assertTrue(service.removeRpcContext(rpc.getSessionId(), rpc));
				rpc.setResultCode(0);
				rpc.setFutureResultOrCallHandle();
				throw failure;
			}).thenReturn(false);
			var batches = new BPrepareBatches.Data();
			var ex = assertThrows(RuntimeException.class, () -> CommitAgent.sendCommit(socket, batches, 5000, "A"));
			assertFalse(ex instanceof CommitRocks.PreCommitConflictException);
			assertSame(failure, ex.getCause());
			assertThrows(CommitAgent.PreSendConnectException.class,
					() -> CommitAgent.sendCommit(socket, batches, 5000, "B"));
		} finally {
			service.stop();
		}
	}
}
