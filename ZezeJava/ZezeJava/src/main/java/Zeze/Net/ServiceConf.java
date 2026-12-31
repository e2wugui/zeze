package Zeze.Net;

import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.function.Consumer;
import Zeze.Config;
import Zeze.Services.Handshake.KeyExchange;
import Zeze.Services.HandshakeOptions;
import Zeze.Util.BitConverter;
import Zeze.Util.Cert;
import Zeze.Util.IntHashSet;
import Zeze.Util.Str;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * 单个服务的声明。配置完成后可供多个 Service 并发读取，使用期间不要修改定义。
 */
public final class ServiceConf {
	private final String name;
	private SocketOptions socketOptions = new SocketOptions();
	private HandshakeOptions handshakeOptions = new HandshakeOptions();
	private final ArrayList<AcceptorConf> acceptors = new ArrayList<>();
	private final LinkedHashMap<String, ConnectorConf> connectors = new LinkedHashMap<>();
	private final LinkedHashMap<String, WebsocketConf> websockets = new LinkedHashMap<>();
	private int maxConnections = 1024; // 适合绝大多数网络服务，对于连接机，比如Linkd，Gated等需要自己加大。
	private @Nullable String haProxyKey;

	public String getName() {
		return name;
	}

	public SocketOptions getSocketOptions() {
		return socketOptions;
	}

	public void setSocketOptions(SocketOptions value) {
		//noinspection ConstantValue
		if (value != null)
			socketOptions = value;
	}

	public HandshakeOptions getHandshakeOptions() {
		return handshakeOptions;
	}

	public void setHandshakeOptions(HandshakeOptions value) {
		//noinspection ConstantValue
		if (value != null)
			handshakeOptions = value;
	}

	public int getMaxConnections() {
		return maxConnections;
	}

	public @Nullable String getHaProxyKey() {
		return haProxyKey;
	}

	public void setHaProxyKey(@Nullable String value) {
		haProxyKey = value;
	}

	public void addAcceptor(AcceptorConf listener) {
		for (var a : acceptors) {
			if (a.getName().equals(listener.getName()))
				throw new IllegalStateException("Duplicate Acceptor=" + listener.getName());
		}
		acceptors.add(listener);
	}

	public void forEachAcceptor(Consumer<AcceptorConf> action) {
		acceptors.forEach(action);
	}

	public @Nullable AcceptorConf firstAcceptor() {
		return acceptors.isEmpty() ? null : acceptors.getFirst();
	}

	public int acceptorCount() {
		return acceptors.size();
	}

	public void addConnector(ConnectorConf connector) {
		if (connectors.putIfAbsent(connector.getName(), connector) != null)
			throw new IllegalStateException("Duplicate Connector=" + connector.getName());
	}

	public @Nullable ConnectorConf findConnector(String host, int port) {
		return connectors.get(host + "_" + port);
	}

	public void clearConnectors() {
		connectors.clear();
	}

	public void removeConnector(ConnectorConf connector) {
		connectors.remove(connector.getName(), connector);
	}

	public @Nullable ConnectorConf firstConnector() {
		return connectors.isEmpty() ? null : connectors.firstEntry().getValue();
	}

	public void forEachConnector(Consumer<ConnectorConf> action) {
		connectors.values().forEach(action);
	}

	public int connectorCount() {
		return connectors.size();
	}

	public void addWebsocket(WebsocketConf websocket) {
		if (websockets.putIfAbsent(websocket.path(), websocket) != null)
			throw new IllegalStateException("Duplicate Websocket=" + websocket.path());
	}

	public void forEachWebsocket(Consumer<WebsocketConf> action) {
		websockets.values().forEach(action);
	}

	public ServiceConf() {
		name = "";
	}

	public ServiceConf(Config conf, Element self) {
		name = self.getAttribute("Name").trim();

		String attr;

		// SocketOptions
		attr = self.getAttribute("NoDelay");
		if (!attr.isBlank())
			getSocketOptions().setNoDelay(Boolean.parseBoolean(attr));

		attr = self.getAttribute("SendBuffer");
		if (!attr.isBlank())
			getSocketOptions().setSendBuffer(Str.parseIntSize(attr));

		attr = self.getAttribute("ReceiveBuffer");
		if (!attr.isBlank())
			getSocketOptions().setReceiveBuffer(Str.parseIntSize(attr));

		attr = self.getAttribute("InputBufferMaxProtocolSize");
		if (!attr.isBlank())
			getSocketOptions().setInputBufferMaxProtocolSize(Str.parseIntSize(attr));

		attr = self.getAttribute("OutputBufferMaxSize");
		if (!attr.isBlank())
			getSocketOptions().setOutputBufferMaxSize(Str.parseLongSize(attr));

		attr = self.getAttribute("Backlog");
		if (!attr.isBlank())
			getSocketOptions().setBacklog(Integer.parseInt(attr));

		getSocketOptions().setTimeThrottle(self.getAttribute("TimeThrottle"));

		attr = self.getAttribute("TimeThrottleSeconds");
		if (!attr.isBlank())
			getSocketOptions().setTimeThrottleSeconds(Integer.parseInt(attr));

		attr = self.getAttribute("TimeThrottleLimit");
		if (!attr.isBlank())
			getSocketOptions().setTimeThrottleLimit(Integer.parseInt(attr));

		attr = self.getAttribute("TimeThrottleBandwidth");
		if (!attr.isBlank())
			getSocketOptions().setTimeThrottleBandwidth(Str.parseIntSize(attr));

		attr = self.getAttribute("OverBandwidth");
		if (!attr.isBlank())
			getSocketOptions().setOverBandwidth(Str.parseLongSize(attr));

		attr = self.getAttribute("OverBandwidthFusingRate");
		if (!attr.isBlank())
			getSocketOptions().setOverBandwidthFusingRate(Double.parseDouble(attr));
		attr = self.getAttribute("OverBandwidthNormalRate");
		if (!attr.isBlank())
			getSocketOptions().setOverBandwidthNormalRate(Double.parseDouble(attr));

		attr = self.getAttribute("CloseWhenMissHandle");
		if (!attr.isBlank())
			getSocketOptions().setCloseWhenMissHandle(Boolean.parseBoolean(attr));

		// HandshakeOptions
		attr = self.getAttribute("DhGroups");
		if (!attr.isBlank()) {
			getHandshakeOptions().setDhGroups(new IntHashSet());
			for (String dg : attr.split(",", -1)) {
				String dgTmp = dg.strip();
				if (!dgTmp.isEmpty())
					getHandshakeOptions().addDhGroup(Integer.parseInt(dgTmp));
			}
		}
		attr = self.getAttribute("SecureIp");
		if (!attr.isBlank()) {
			try {
				getHandshakeOptions().setSecureIp(InetAddress.getByName(attr).getAddress());
			} catch (Exception ex) {
				throw new IllegalStateException(ex);
			}
		}
		attr = self.getAttribute("RsaPubKey");
		if (!attr.isBlank()) {
			try {
				getHandshakeOptions().setRsaPubKey(
						Cert.loadRsaPublicKey(new BigInteger(1, BitConverter.toBytes(attr)), KeyExchange.pubKeyE));
			} catch (Exception ex) {
				throw new IllegalStateException(ex);
			}
		}
		attr = self.getAttribute("RsaPriKeyFile");
		if (!attr.isBlank()) {
			try {
				getHandshakeOptions().setRsaPriKey(Cert.loadRsaPrivateKey(Files.readAllBytes(Path.of(attr))));
			} catch (Exception ex) {
				throw new IllegalStateException(ex);
			}
		}

		attr = self.getAttribute("CompressS2c");
		if (!attr.isBlank())
			getHandshakeOptions().setCompressS2c(Integer.parseInt(attr));

		attr = self.getAttribute("CompressC2s");
		if (!attr.isBlank())
			getHandshakeOptions().setCompressC2s(Integer.parseInt(attr));

		attr = self.getAttribute("EncryptType");
		if (!attr.isBlank())
			getHandshakeOptions().setEncryptType(Integer.parseInt(attr));

		attr = self.getAttribute("maxConnections");
		if (!attr.isBlank())
			maxConnections = Integer.parseInt(attr);

		attr = self.getAttribute("KeepCheckPeriod");
		if (!attr.isBlank())
			getHandshakeOptions().setKeepCheckPeriod(Integer.parseInt(attr));

		attr = self.getAttribute("KeepRecvTimeout");
		if (!attr.isBlank())
			getHandshakeOptions().setKeepRecvTimeout(Integer.parseInt(attr));

		attr = self.getAttribute("KeepSendTimeout");
		if (!attr.isBlank())
			getHandshakeOptions().setKeepSendTimeout(Integer.parseInt(attr));

		if (self.hasAttribute("HaProxyKey"))
			haProxyKey = self.getAttribute("HaProxyKey");

		// connection creator options
		NodeList childNodes = self.getChildNodes();
		for (int i = 0; i < childNodes.getLength(); ++i) {
			Node node = childNodes.item(i);
			if (Node.ELEMENT_NODE != node.getNodeType()) {
				continue;
			}

			Element e = (Element)node;
			switch (e.getNodeName()) {
			case "Acceptor":
				addAcceptor(new AcceptorConf(e));
				break;
			case "Connector":
				addConnector(new ConnectorConf(e));
				break;
			case "Websocket":
				addWebsocket(new WebsocketConf(e.getAttribute("Path")));
				break;
			default:
				throw new IllegalStateException("unknown node name: " + e.getNodeName());
			}
		}

		// 所有子节点校验通过后再发布配置。
		if (name.isBlank())
			conf.setDefaultServiceConf(this);
		else if (conf.getServiceConfMap().putIfAbsent(name, this) != null)
			throw new IllegalStateException("Duplicate ServiceConf " + name);
	}
}
