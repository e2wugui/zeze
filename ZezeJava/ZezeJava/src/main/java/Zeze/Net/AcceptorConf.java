package Zeze.Net;

import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;

/** 监听地址定义。可在创建 Service 前调整地址。 */
public class AcceptorConf {
	private String ip;
	private int port;

	public AcceptorConf(int port, @Nullable String ip) {
		this.ip = resolveIp(ip != null ? ip : "");
		this.port = port;
	}

	AcceptorConf(Element self) {
		ip = self.getAttribute("Ip");
		String attr = self.getAttribute("Port");
		port = attr.isEmpty() ? 0 : Integer.parseInt(attr);
		ip = resolveIp(ip);
	}

	static String resolveIp(String ip) {
		if (ip.equals("@internal"))
			ip = Helper.selectOneIpAddress(true);
		else if (ip.equals("@external"))
			ip = Helper.selectOneIpAddress(false);
		else
			return ip;

		if (ip.isBlank())
			throw new IllegalStateException("Acceptor.Ip invalid: " + ip);
		return ip;
	}

	public String getIp() {
		return ip;
	}

	public void setIp(@Nullable String ip) {
		this.ip = ip != null ? ip : "";
	}

	public int getPort() {
		return port;
	}

	public void setPort(int port) {
		this.port = port;
	}

	public String getName() {
		return ip + '_' + port;
	}

	public Acceptor create() {
		return new Acceptor(port, ip);
	}
}
