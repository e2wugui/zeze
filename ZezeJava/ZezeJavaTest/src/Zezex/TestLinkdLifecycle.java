package Zezex;

import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.Objects;
import Zeze.Application;
import Zeze.Net.ServiceConf;
import Zeze.Net.AcceptorConf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import static org.junit.jupiter.api.Assertions.*;

@Isolated
public class TestLinkdLifecycle {
	@Test
	void bindFailureRollsBackAndNormalStopReleasesAllListeners() throws Exception {
		try (var queue = new ServerSocket(); var occupied = new ServerSocket()) {
			queue.bind(new InetSocketAddress("127.0.0.1", 0));
			queue.setSoTimeout(10000);
			occupied.bind(new InetSocketAddress(0));
			var config = ZezexTestEnv.loadConfig("linkd.xml", 1, queue.getLocalPort());
			try (var failed = App.create(config, -1, 0, 0, occupied.getLocalPort())) {
				assertThrows(BindException.class, failed::start);
				assertEquals(Application.StartState.eStopped, failed.Zeze.getStartState());
			}

			var fresh = ZezexTestEnv.loadConfig("linkd.xml", 1, queue.getLocalPort());
			var console = new AcceptorConf(0, "127.0.0.1");
			var conf = new ServiceConf();
			conf.addAcceptor(console);
			fresh.getServiceConfMap().put("Zeze.Arch.CommandConsole", conf);
			try (var app = App.create(fresh, -1, 0, 0)) {
				app.start();
				assertEquals(0, console.getPort());
				var listeners = new java.util.ArrayList<Zeze.Net.Acceptor>();
				app.LinkdApp.commandConsoleService.forEachAcceptor(listeners::add);
				var active = listeners.getFirst();
				assertTrue(app.LinkdApp.commandConsoleService.getOneAcceptorAddress().getValue() > 0);
				assertTrue(app.LinkdApp.providerPort > 0);
				assertTrue(app.getHttpServer().getPort() > 0);
				assertTrue(Objects.requireNonNull(app.LinkdApp.getLinkdLoad()).getLinkdPort() > 0);
				try (var connection = queue.accept()) {
					connection.setSoTimeout(10000);
					app.stop();
					assertNull(active.getSocket());
					connection.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
				}
			}
		}
	}
}
