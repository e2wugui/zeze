package Zeze.Transaction;

import java.io.IOException;
import Zeze.Application;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Protocol;
import Zeze.Util.TaskSpec;
import Zeze.Net.ProtocolHandle;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.GlobalCacheManager.Login;
import Zeze.Services.GlobalCacheManager.ReLogin;
import Zeze.Util.Reflect;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;

/** 与 GlobalCacheManager 的客户端连接服务：负责 Login/ReLogin 握手与 Reduce 等协议的关键派发。 */
public final class GlobalClient extends Service {
	private static final IOException loginException = new IOException("login failed");
	private static final IOException reloginTimeoutException = new IOException("relogin timeout");

	private final Application zeze;

	public GlobalClient(GlobalAgent agent, @Nullable Application zeze) {
		super(agent.getZeze().getProjectName() + ".GlobalClient", zeze);
		this.zeze = agent.getZeze();
	}

	@Override
	public void OnHandshakeDone(AsyncSocket so) {
		// HandshakeDone 在 login|reLogin 完成以后才设置。

		if (!(so.getUserState() instanceof GlobalAgent.Agent agent))
			throw new IllegalStateException("GlobalClient socket missing Agent userState: " + so);
		if (agent.getLoginTimes().get() > 0) {
			var reLogin = new ReLogin();
			reLogin.Argument.serverId = zeze.getConfig().getServerId();
			reLogin.Argument.globalCacheManagerHashIndex = agent.getGlobalCacheManagerHashIndex();
			// 必须携带 debugMode，否则 GCM processReLogin 会覆盖会话的调试豁免。
			reLogin.Argument.debugMode = Reflect.inDebugMode;
			// GCM 侧逐 key release 耗时可能超过默认 5s，使用可配登录超时。
			reLogin.setTimeout(zeze.getConfig().getGlobalCacheManagerLoginTimeout());
			logger.debug("GlobalClient Send ReLogin: {}", reLogin.Argument);
			reLogin.Send(so, (ThisRpc) -> {
				if (reLogin.isTimeout()) {
					so.close(reloginTimeoutException);
				} else if (reLogin.getResultCode() != 0) {
					// 清理本地已经分配的记录锁。
					// 1. 关闭网络。
					so.close(new IOException("GlobalAgent.ReLogin Fail code=" + reLogin.getResultCode()));
					var connector = so.getConnector();
					if (connector == null)
						throw new IllegalStateException("GlobalClient socket missing connector: " + so);
					connector.stop();
					// 2. 开始清理，由守护线程保护，必须成功。
					agent.startRelease(zeze, () -> {
						// 3. 重置登录次数，下一次连接成功，会发送Login。
						agent.getLoginTimes().getAndSet(0);
						// 4. 开始网络连接。
						connector.start();
					});
				} else {
					logger.debug("GlobalClient Recv Login 1");
					agent.getLoginTimes().getAndIncrement();
					agent.setActiveTime(System.currentTimeMillis());
					super.OnHandshakeDone(so);
				}
				return 0;
			});
		} else {
			var login = new Login();
			login.Argument.serverId = zeze.getConfig().getServerId();
			login.Argument.globalCacheManagerHashIndex = agent.getGlobalCacheManagerHashIndex();
			login.Argument.debugMode = Reflect.inDebugMode;
			login.setTimeout(zeze.getConfig().getGlobalCacheManagerLoginTimeout()); // 同ReLogin
			logger.debug("GlobalClient Send Login: {}", login.Argument);
			login.Send(so, (ThisRpc) -> {
				if (login.isTimeout() || login.getResultCode() != 0) {
					logger.error("GlobalClient Recv Login. isTimeout={}, resultCode={}",
							login.isTimeout(), login.getResultCode());
					so.close(loginException);
				} else {
					logger.debug("GlobalClient Recv Login 2");
					agent.setActiveTime(System.currentTimeMillis());
					agent.getLoginTimes().getAndIncrement();
					agent.initialize(login.Result.maxNetPing,
							login.Result.serverProcessTime, login.Result.serverReleaseTimeout);
					super.OnHandshakeDone(so);
				}
				return 0;
			});
		}
	}

	@Override
	public void dispatchProtocol(long typeId, ByteBuffer bb, ProtocolFactoryHandle<?> factoryHandle,
								 @Nullable AsyncSocket so) throws Exception {
		// 不支持事务
		var p = decodeProtocol(typeId, bb, factoryHandle, so);
		p.dispatch(this, factoryHandle);
	}

	@Override
	public void dispatchProtocol(Protocol<?> p,
								 ProtocolFactoryHandle<?> factoryHandle) throws Exception {
		// Reduce 很重要。必须得到执行，不能使用默认线程池(Task.Run),防止饥饿。
		Task.getCriticalThreadPool().execute(() -> TaskSpec.ofFunc(() -> p.handle(this, factoryHandle), p).call());
	}

	@Override
	public <P extends Protocol<?>>
	void dispatchRpcResponse(P rpc, ProtocolHandle<P> responseHandle,
							 ProtocolFactoryHandle<?> factoryHandle) throws Exception {
		// global rpc 没有异步调用，仅仅future.setResult。直接io线程调用。
		try {
			responseHandle.handle(rpc);
		} catch (Throwable e) { // run handle. 必须捕捉所有异常。logger.error
			logger.error("Agent.NetClient.dispatchRpcResponse", e);
		}
	}
}
