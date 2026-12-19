package Zeze.Transaction;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Application;
import Zeze.Config;
import Zeze.Services.Daemon;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

@Fast
@Isolated("Only the public constructor reads the process-wide daemon settings")
public class TestDaemonPeerProperties {
	@Test
	@Timeout(12)
	void externalDaemonRequiresAndRegistersTheConfiguredInstance() throws Exception {
		var config = new Config();
		config.setNoDatabase(true);
		config.setServiceManager("disable");
		var app = new Application("DaemonPeerProperties", config);
		var agents = new GlobalAgentBase[0];
		try (var peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
			 var executor = Executors.newSingleThreadExecutor()) {
			peer.setSoTimeout(3000);
			var port = System.setProperty(Daemon.propertyNamePort, Integer.toString(peer.getLocalPort()));
			var id = System.clearProperty(Daemon.propertyNameInstanceId);
			AchillesHeelDaemon daemon;
			try {
				assertThrows(IllegalStateException.class, () -> new AchillesHeelDaemon(app, agents));
				System.setProperty(Daemon.propertyNameInstanceId, "881");
				daemon = new AchillesHeelDaemon(app, agents);
			} finally {
				restore(Daemon.propertyNameInstanceId, id);
				restore(Daemon.propertyNamePort, port);
			}
			try {
				var register = assertInstanceOf(Daemon.Register.class, Daemon.receiveCommand(peer));
				assertEquals(881, register.instanceId);
				var stopped = executor.submit(daemon::stopAndJoin);
				while (true) {
					var cmd = Daemon.receiveCommand(peer);
					if (cmd instanceof Daemon.Unregister request) {
						Daemon.sendCommand(peer, requireNonNull(request.peer),
								new Daemon.CommonResult(request.reliableSerialNo, register.instanceId, 0));
						break;
					}
				}
				stopped.get(5, TimeUnit.SECONDS);
			} finally {
				daemon.stopAndJoin();
			}
		}
	}

	private static void restore(String key, @Nullable String value) {
		if (value == null)
			System.clearProperty(key);
		else
			System.setProperty(key, value);
	}
}
