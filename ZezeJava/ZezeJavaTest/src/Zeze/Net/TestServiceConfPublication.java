package Zeze.Net;

import javax.xml.parsers.DocumentBuilderFactory;
import Zeze.Config;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Fast
public class TestServiceConfPublication {
	@Test
	public void publishesOnlyCompleteNamedAndDefaultConfigurations() throws Exception {
		var config = new Config();
		var originalDefault = config.getDefaultServiceConf();
		var document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
		var service = document.createElement("ServiceConf");
		var acceptor = document.createElement("Acceptor");
		service.appendChild(acceptor);
		var unknown = document.createElement("Unknown");
		service.appendChild(unknown);

		assertThrows(IllegalStateException.class, () -> new ServiceConf(config, service));
		assertSame(originalDefault, config.getDefaultServiceConf());

		service.setAttribute("Name", "configured");
		assertThrows(IllegalStateException.class, () -> new ServiceConf(config, service));
		assertFalse(config.getServiceConfMap().containsKey("configured"));

		service.removeChild(unknown);
		var complete = new ServiceConf(config, service);
		assertSame(complete, config.getServiceConfMap().get("configured"));
		assertEquals(1, complete.acceptorCount());
	}

	@Test
	void servicesShareOnlyDefinitions() throws Exception {
		var config = new Config();
		var definition = new ServiceConf();
		var connection = new ConnectorConf("127.0.0.1", 1, false);
		connection.setInitialReconnectDelay(250);
		definition.addConnector(connection);
		definition.addWebsocket(new WebsocketConf("/socket"));
		definition.getHandshakeOptions().setKeepRecvTimeout(15);
		config.getServiceConfMap().put("shared", definition);
		var first = new Service("shared", config);
		var second = new Service("shared", config);
		assertSame(definition, first.getConfig());
		assertSame(definition, second.getConfig());
		var a = first.findConnector("127.0.0.1", 1);
		var b = second.findConnector("127.0.0.1", 1);
		assertNotSame(a, b);
		assertSame(first, a.getService());
		a.setInitialReconnectDelay(500);
		assertEquals(250, b.getInitialReconnectDelay());
		assertEquals(250, connection.getInitialReconnectDelay());
		assertSame(second, b.getService());
		first.removeConnector(a);
		assertEquals(0, first.connectorCount());
		assertEquals(1, second.connectorCount());
		assertEquals(1, definition.connectorCount());
		first.forEachWebsocket(w -> {
			assertSame(first, w.getService());
			second.forEachWebsocket(other -> {
				assertNotSame(w, other);
				assertSame(second, other.getService());
			});
		});
		first.getSocketOptions().setNoDelay(true);
		first.getHandshakeOptions().setKeepRecvTimeout(7);
		assertNull(second.getSocketOptions().getNoDelay());
		assertNull(definition.getSocketOptions().getNoDelay());
		assertEquals(15, second.getHandshakeOptions().getKeepRecvTimeout());
		assertEquals(15, definition.getHandshakeOptions().getKeepRecvTimeout());
		assertThrows(IllegalStateException.class, () -> first.addConnector(b));
		assertEquals(0, first.connectorCount());
	}

	@Test
	void stoppingOneListenerKeepsOtherServiceLive() throws Exception {
		Zeze.Util.Task.tryInitThreadPool();
		var config = new Config();
		var definition = new ServiceConf();
		var listener = new AcceptorConf(0, "127.0.0.1");
		definition.addAcceptor(listener);
		config.getServiceConfMap().put("shared", definition);
		var first = new Service("shared", config);
		var second = new Service("shared", config);
		try {
			first.start();
			second.start();
			int port = second.getOneAcceptorAddress().getValue();
			assertTrue(port > 0);
			assertTrue(first.getOneAcceptorAddress().getValue() != port);
			first.stop();
			assertEquals(0, listener.getPort());
			try (var socket = new java.net.Socket("127.0.0.1", port)) {
				assertTrue(socket.isConnected());
			}
		} finally {
			first.stop();
			second.stop();
		}
	}

	public static final class CustomConnector extends Connector {
		final String marker;

		public CustomConnector(Element e) {
			super(e);
			marker = e.getAttribute("Marker");
			e.removeAttribute("Marker");
		}
	}

	@Test
	void xmlCreatesIndependentCustomConnectors() throws Exception {
		var config = new Config();
		var document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
		var service = document.createElement("ServiceConf");
		service.setAttribute("Name", "custom");
		var connector = document.createElement("Connector");
		connector.setAttribute("HostNameOrAddress", "localhost");
		connector.setAttribute("Port", "7001");
		connector.setAttribute("MaxReconnectDelay", "13");
		connector.setAttribute("Class", CustomConnector.class.getName());
		connector.setAttribute("Marker", "original");
		service.appendChild(connector);
		new ServiceConf(config, service);
		// 两个实例的构造器都可独立读取、修改自己的 XML 扩展属性。
		try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
			var first = executor.submit(() -> new Service("custom", config));
			var second = executor.submit(() -> new Service("custom", config));
			var a = (CustomConnector)first.get().findConnector("localhost", 7001);
			var b = (CustomConnector)second.get().findConnector("localhost", 7001);
			assertNotSame(a, b);
			assertEquals(13000, a.getMaxReconnectDelay());
			assertEquals("original", a.marker);
			assertEquals("original", b.marker);
			assertEquals("original", connector.getAttribute("Marker"));
		}
	}
}
