package Zeze.Services;

import org.jspecify.annotations.Nullable;
import Zeze.Builtin.LoginQueueServer.AnnounceSecret;
import Zeze.Builtin.LoginQueueServer.BSecret;
import Zeze.Builtin.LoginQueueServer.ReportLinkLoad;
import Zeze.Builtin.LoginQueueServer.ReportProviderLoad;
import Zeze.Builtin.Provider.BLoad;
import Zeze.Config;
import Zeze.Net.Service;

/**
 * 登录队列客户端Agent（服务端侧）：provider/linkd连接LoginQueueServer，
 * 接收secret并周期上报自身负载。
 */
public class LoginQueueAgent extends AbstractLoginQueueAgent {
	/** 连接 LoginQueueServer 的客户端网络服务。 */
	public static class LoginQueueAgentService extends Service {
		public LoginQueueAgentService(Config config) {
			super("LoginQueueAgent", config);
		}
	}

	private final LoginQueueAgentService service;
	// 协议处理线程写、linkd的Auth处理线程读，跨线程发布需要volatile（与onConnected一致）。
	private volatile BSecret.@Nullable Data secret;
	private final int serverId;
	private final String serviceIp;
	private final int servicePort;
	private volatile @Nullable Runnable onConnected;

	public LoginQueueAgent(Config config, int serverId, String serviceIp, int servicePort) {
		this.serverId = serverId;
		this.serviceIp = serviceIp;
		this.servicePort = servicePort;

		this.service = new LoginQueueAgentService(config);
		RegisterProtocols(this.service);
	}

	public void start() throws Exception {
		service.start();
	}

	public void stop() throws Exception {
		service.stop();
	}

	public BSecret.@Nullable Data getSecret() {
		return secret;
	}

	/** 连接建立（收到AnnounceSecret）后回调；LoadBase用它立即上报一次负载，消除冷启动后LoginQueue看不到本服务的窗口。 */
	public void setOnConnected(@Nullable Runnable onConnected) {
		this.onConnected = onConnected;
	}

	@Override
	protected long ProcessAnnounceSecret(AnnounceSecret r) {
		secret = r.Argument;
		var cb = onConnected;
		if (null != cb)
			cb.run();
		return 0;
	}

	// 下面两个报告对于一个服务只能二选一。要嘛是link，要嘛是provider。

	public void reportLinkLoad(BLoad.Data load) {
		reportLinkLoad(load, servicePort, 0);
	}

	public void reportLinkLoad(BLoad.Data load, int linkPort, int webSocketPort) {
		var p = new ReportLinkLoad();
		p.Argument.setWebSocketPort(webSocketPort);
		p.Argument.setServerId(serverId);
		p.Argument.setServiceIp(serviceIp);
		p.Argument.setServicePort(linkPort);
		p.Argument.setLoad(load);
		p.Send(service.GetSocket());
	}

	public void reportProviderLoad(BLoad.Data load) {
		var p = new ReportProviderLoad();
		p.Argument.setServerId(serverId);
		p.Argument.setServiceIp(serviceIp);
		p.Argument.setServicePort(servicePort);
		p.Argument.setLoad(load);
		p.Send(service.GetSocket());
	}
}
