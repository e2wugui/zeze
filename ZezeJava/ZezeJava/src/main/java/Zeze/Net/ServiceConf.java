package Zeze.Net;

import java.math.BigInteger;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import Zeze.Config;
import Zeze.Netty.HttpServer;
import Zeze.Services.Handshake.KeyExchange;
import Zeze.Services.HandshakeOptions;
import Zeze.Util.Action1;
import Zeze.Util.Cleanup;
import Zeze.Util.BitConverter;
import Zeze.Util.Cert;
import Zeze.Util.Func3;
import Zeze.Util.IntHashSet;
import Zeze.Util.OutObject;
import Zeze.Util.Str;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * 单个服务的配置：socket/握手选项、Acceptor/Connector/Websocket 集合与 XML 解析。
 */
public final class ServiceConf extends ReentrantLock {
	private @Nullable Service service;
	private final String name;
	private SocketOptions socketOptions = new SocketOptions();
	private HandshakeOptions handshakeOptions = new HandshakeOptions();
	private final ConcurrentHashMap<String, Acceptor> acceptors = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Connector> connectors = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, WebsocketHandle> websockets = new ConcurrentHashMap<>();
	private @Nullable HttpServer httpServer;
	private int maxConnections = 1024; // 适合绝大多数网络服务，对于连接机，比如Linkd，Gated等需要自己加大。
	private @Nullable String haProxyKey;

	public @Nullable Service getService() {
		return service;
	}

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

	public void setService(Service service) {
		lock();
		try {
			if (this.service != null) {
				throw new IllegalStateException(String.format("ServiceConf of '%s' Service != null", getName()));
			}
			this.service = service;
			forEachAcceptor(a -> a.SetService(service));
			forEachConnector(c -> c.SetService(service));
			forEachWebsocket(c -> c.setService(service));
		} finally {
			unlock();
		}
	}

	public void setHttpServer(HttpServer httpServer) {
		lock();
		try {
			this.httpServer = httpServer;
			forEachWebsocket(ws -> {
				if (ws.getHttpServer() == null)
					ws.setHttpServer(httpServer);
			});
		} finally {
			unlock();
		}
	}

	public void addWebsocket(WebsocketHandle websocket) {
		if (null != websockets.putIfAbsent(websocket.getName(), websocket)) {
			throw new IllegalStateException("Duplicate Connector=" + websocket.getName());
		}
		if (httpServer != null && websocket.getHttpServer() == null)
			websocket.setHttpServer(httpServer);
		if (service != null) // Config.parse 阶段 service 尚未赋值，之后由 setService 统一设置
			websocket.setService(service);
	}

	public void addConnector(Connector connector) {
		if (null != connectors.putIfAbsent(connector.getName(), connector)) {
			throw new IllegalStateException("Duplicate Connector=" + connector.getName());
		}
		if (service != null) // 同上
			connector.SetService(service);
	}

	public @Nullable Connector findConnector(String name) {
		return connectors.get(name);
	}

	public @Nullable Connector findConnector(String host, int port) {
		return findConnector(host + "_" + port);
	}

	/**
	 * 查找，不存在则创建。
	 *
	 * @param host          peer address or name
	 * @param port          peer port
	 * @param autoReconnect auto reconnect when socket close.
	 * @param getOrAdd      out. connector returned.
	 * @return true if addNew
	 */
	public boolean tryGetOrAddConnector(String host, int port, boolean autoReconnect,
										@Nullable OutObject<Connector> getOrAdd) {
		return tryGetOrAddConnector(host, port, autoReconnect, getOrAdd, Connector::new);
	}

	public boolean tryGetOrAddConnector(String host, int port, boolean autoReconnect,
										@Nullable OutObject<Connector> getOrAdd,
										Func3<String, Integer, Boolean, Connector> cf) {
		var name = host + "_" + port;
		final var addNew = new OutObject<Connector>();
		var c = connectors.computeIfAbsent(name, __ -> {
			Connector add;
			try {
				add = cf.call(host, port, autoReconnect);
			} catch (Exception e) {
				throw Task.forceThrow(e);
			}
			if (service != null) // Dbh2 等场景直接使用 ServiceConf，没有关联 Service
				add.SetService(service);
			addNew.value = add;
			return add;
		});
		if (getOrAdd != null)
			getOrAdd.value = c;
		return addNew.value != null;
	}

	public void removeConnector(Connector c) {
		connectors.remove(c.getName(), c);
	}

	public void ForEachConnector(Action1<Connector> action) throws Exception {
		for (var c : connectors.values()) {
			action.run(c);
		}
	}

	public void forEachConnector(Consumer<Connector> action) {
		for (var a : connectors.values())
			action.accept(a);
	}

	public int connectorCount() {
		return connectors.size();
	}

	public boolean forEachConnector2(Predicate<Connector> func) {
		for (var c : connectors.values()) {
			if (!func.test(c))
				return false;
		}
		return true;
	}

	public void addAcceptor(Acceptor a) {
		if (null != acceptors.putIfAbsent(a.getName(), a)) {
			throw new IllegalStateException("Duplicate Acceptor=" + a.getName());
		}
		a.SetService(service);
	}

	public void removeAcceptor(Acceptor a) {
		acceptors.remove(a.getName(), a);
	}

	public void ForEachAcceptor(Action1<Acceptor> action) throws Exception {
		for (var a : acceptors.values())
			action.run(a);
	}

	public void forEachAcceptor(Consumer<Acceptor> action) {
		for (var a : acceptors.values())
			action.accept(a);
	}

	public boolean forEachAcceptor2(Function<Acceptor, Boolean> func) {
		for (var a : acceptors.values()) {
			if (!func.apply(a))
				return false;
		}
		return true;
	}

	public void forEachWebsocket(Consumer<WebsocketHandle> action) {
		for (var w : websockets.values())
			action.accept(w);
	}

	public int acceptorCount() {
		return acceptors.size();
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
				addAcceptor(new Acceptor(e));
				break;
			case "Connector":
				addConnector(Connector.Create(e));
				break;
			case "Websocket":
				addWebsocket(new WebsocketHandle(e));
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

	public void start() {
		forEachAcceptor(Acceptor::start);
		forEachConnector(Connector::start);
		forEachWebsocket(WebsocketHandle::start);
	}

	public void stop() {
		var errors = new Cleanup();
		forEachAcceptor(acceptor -> errors.run(acceptor::stop));
		forEachConnector(connector -> errors.run(connector::stop));
		forEachWebsocket(websocket -> errors.run(websocket::stop));
		errors.throwIfFailed();
	}

	public void stopListen() {
		forEachAcceptor(Acceptor::stop);
	}
}
