package Zeze.Net;

/** HTTP 服务在运行时由 WebsocketHandle.setHttpServer 绑定。 */
public record WebsocketConf(String path) {
	public WebsocketHandle create() {
		return new WebsocketHandle(path, null);
	}
}
