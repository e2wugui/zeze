package Zeze.Net;

import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;

/** 一个连接的创建参数。自定义连接器可以重写 create，每次返回新的未绑定实例。 */
public class ConnectorConf {
	private final String host;
	private final int port;
	private final @Nullable String url;
	private final boolean autoReconnect;
	private int maxReconnectDelay = 8000;
	private int initialReconnectDelay = 1000;
	private final @Nullable Element custom;

	public ConnectorConf(String host, int port, boolean autoReconnect) {
		this.host = host;
		this.port = port;
		this.autoReconnect = autoReconnect;
		url = null;
		custom = null;
	}

	public ConnectorConf(boolean autoReconnect, String url) {
		if (url.isBlank())
			throw new IllegalArgumentException("url is blank.");
		this.url = url;
		this.autoReconnect = autoReconnect;
		host = "";
		port = 0;
		custom = null;
	}

	ConnectorConf(Element e) {
		this(e, true);
	}

	ConnectorConf(Element e, boolean keepCustomAttributes) {
		host = e.getAttribute("HostNameOrAddress");
		var address = e.getAttribute("Url");
		url = address.isBlank() ? null : address;
		port = url == null ? Integer.parseInt(e.getAttribute("Port")) : 0;
		autoReconnect = Boolean.parseBoolean(e.getAttribute("IsAutoReconnect"));
		var delay = e.getAttribute("MaxReconnectDelay");
		if (!delay.isEmpty())
			setMaxReconnectDelay(Integer.parseInt(delay) * 1000);
		// 只有 Class 扩展需要保留自定义属性。
		custom = keepCustomAttributes && !e.getAttribute("Class").isEmpty() ? (Element)e.cloneNode(true) : null;
	}

	public final String getName() {
		return url != null ? url : host + '_' + port;
	}

	public final String getHostNameOrAddress() {
		return host;
	}

	public final int getPort() {
		return port;
	}

	public final boolean isAutoReconnect() {
		return autoReconnect;
	}

	public final @Nullable String getUrl() {
		return url;
	}

	public final int getMaxReconnectDelay() {
		return maxReconnectDelay;
	}

	public final void setMaxReconnectDelay(int value) {
		maxReconnectDelay = Math.max(value, 1000);
	}

	public final int getInitialReconnectDelay() {
		return initialReconnectDelay;
	}

	public final void setInitialReconnectDelay(int value) {
		initialReconnectDelay = Math.max(value, 50);
	}

	public Connector create() {
		if (custom != null) {
			Element element;
			synchronized (custom) {
				element = (Element)custom.cloneNode(true);
			}
			return Connector.Create(element);
		}
		return new Connector(this);
	}
}
