package Zeze.Dbh2.Master;
import Zeze.Builtin.Dbh2.Master.*;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Util.Task;
import java.nio.file.Path;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

public class TestCommitDiscovery {
	private RegisterCommitServer register(AsyncSocket so, int port) {
		var r = new RegisterCommitServer();
		r.setSender(so);
		r.Argument.setHost("localhost");
		r.Argument.setPort(port);
		return r;
	}
	@Test void failedRegistrationReply(@TempDir Path dir) throws Exception {
		Task.tryInitThreadPool();
		var m = new Master(dir.toString(), new Config());
		try {
			var a = mock(AsyncSocket.class);
			var b = mock(AsyncSocket.class);
			var sub = mock(AsyncSocket.class);
			when(sub.Send(any(NotifyCommitServers.class))).thenReturn(false, true);
			assertEquals(0,m.ProcessRegisterCommitServerRequest(register(a,20001)));
			var s = new SubscribeCommitServers();
			s.setSender(sub);
			assertEquals(0,m.ProcessSubscribeCommitServersRequest(s));
			assertEquals(1,s.Result.getServers().size());
			var r = register(b,20002);
			when(b.Send(r)).thenThrow(new IllegalStateException("injected reply failure"));
			assertThrows(IllegalStateException.class, () -> m.ProcessRegisterCommitServerRequest(r));
			assertEquals(0,m.ProcessRegisterCommitServerRequest(register(b,20002)));
			var notices = org.mockito.ArgumentCaptor.forClass(NotifyCommitServers.class);
			verify(sub, timeout(4000).times(2)).Send(notices.capture());
			for (var notice : notices.getAllValues()) {
				assertEquals(2, notice.Argument.getVersion());
				assertEquals(2, notice.Argument.getServers().size());
			}
			var current = new SubscribeCommitServers();
			current.setSender(sub);
			assertEquals(0,m.ProcessSubscribeCommitServersRequest(current));
			assertEquals(2,current.Result.getServers().size());
			assertEquals(2, current.Result.getVersion());
		} finally { m.close(); }
	}
}
