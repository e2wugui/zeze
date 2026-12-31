package Zeze.Net;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import Zeze.Netty.HttpExchange;
import Zeze.Netty.HttpHandler;
import Zeze.Netty.HttpServer;
import Zeze.Netty.HttpWebSocketHandle;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import io.netty.buffer.ByteBuf;
import org.jspecify.annotations.Nullable;

/**
 * websocket 路径处理器：把 HTTP 升级连接包装为 Websocket 会话并接入 Service。
 */
public class WebsocketHandle implements HttpWebSocketHandle {
	private final String path;
	private @Nullable HttpServer httpServer;
	private @Nullable Service service;
	private @Nullable HttpHandler registeredHandler;
	private final ConcurrentHashMap<HttpExchange, Websocket> websockets = new ConcurrentHashMap<>();

	public WebsocketHandle(String path, @Nullable HttpServer httpServer) {
		this.path = path;
		this.httpServer = httpServer;
	}

	public synchronized @Nullable HttpServer getHttpServer() {
		return httpServer;
	}

	public synchronized void setHttpServer(@Nullable HttpServer httpServer) {
		this.httpServer = httpServer;
	}

	public synchronized void start() {
		if (null == httpServer)
			throw new IllegalStateException("WebsocketHandle httpServer is not set");
		var handler = new HttpHandler(TransactionLevel.None, DispatchMode.Direct, this);
		httpServer.addHandler(path, handler);
		registeredHandler = handler;
	}

	public synchronized void stop() {
		var server = httpServer;
		var handler = registeredHandler;
		if (server != null && handler != null) {
			server.removeHandler(path, handler);
			registeredHandler = null;
		}
	}

	@Override
	public void onOpen(HttpExchange x) throws Exception {
		var svc = service;
		if (svc == null)
			throw new IllegalStateException("WebsocketHandle service is not set");
		var websocket = new Websocket(x, svc);
		if (null != websockets.putIfAbsent(x, websocket))
			throw new IllegalStateException("duplicate onOpen for a HttpExchange.");
		try {
			svc.tryAccept(websocket);
		} catch (IllegalStateException e) { // too many connections
			websocket.close(e);
		} catch (Exception e) {
			websocket.close(e);
			throw e;
		}
	}

	// status==WebSocketCloseStatus.ABNORMAL_CLOSURE.code()时表示连接被强制关闭
	@Override
	public void onClose(HttpExchange x, int status, String reason) throws Exception {
		var websocket = websockets.remove(x);
		if (null != websocket)
			websocket.close(new IOException("peer closed. status=" + status + " reason=" + reason));
	}

	@Override
	public void onContent(HttpExchange x, ByteBuf content, boolean isText, boolean isFinal) {
		var websocket = websockets.get(x);
		if (null != websocket)
			websocket.processInput(content);
		else
			x.closeConnectionNow();
	}

	public String getName() {
		return path;
	}

	public synchronized void setService(Service service) {
		if (this.service != null)
			throw new IllegalStateException("Websocket already attached: " + path);
		this.service = service;
	}

	public @Nullable Service getService() {
		return service;
	}
}
