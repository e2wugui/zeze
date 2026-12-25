package Zeze.Arch;

import java.util.concurrent.ConcurrentHashMap;
import Zeze.Builtin.ProviderDirect.BModuleRedirectAllHash;
import Zeze.Builtin.ProviderDirect.ModuleRedirect;
import Zeze.Builtin.ProviderDirect.ModuleRedirectAllRequest;
import Zeze.Builtin.ProviderDirect.ModuleRedirectAllResult;
import Zeze.IModule;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Rpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Action0;
import Zeze.Util.Func0;
import Zeze.Util.LongHashMap;
import Zeze.Util.OutObject;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 模块方法重定向的运行时基类：负责按 serverId/hash/all 路由与本地回环执行。
 */
public class RedirectBase {
	private static final Logger logger = LogManager.getLogger(RedirectBase.class);

	public final ConcurrentHashMap<String, RedirectHandle> handles = new ConcurrentHashMap<>();
	public final ProviderApp providerApp;

	public RedirectBase(ProviderApp app) {
		providerApp = app;
	}

	public @Nullable AsyncSocket choiceServer(IModule module, int serverId) {
		return choiceServer(module, serverId, false);
	}

	public @Nullable AsyncSocket choiceServer(IModule module, int serverId, boolean orOtherServer) {
		if (serverId == providerApp.zeze.getConfig().getServerId()) {
			if (!providerApp.isStartLast()) {
				logger.warn("", new IllegalStateException("choiceServer: not after startLast for module="
						+ module.getFullName() + ", serverId=" + serverId));
			}
			return null; // is Local
		}
		var directService = providerApp.requireProviderDirectService();
		var ps = directService.providerByServerId.get(serverId);
		if (ps == null) {
			if (!providerApp.isStartLast()) {
				throw new IllegalStateException("choiceServer: not after startLast for module="
						+ module.getFullName() + ", serverId=" + serverId);
			}
			directService.waitDirectServerReady(serverId, 120_000);
			ps = directService.providerByServerId.get(serverId);
			if (ps == null) {
				if (orOtherServer)
					return choiceHash(module, serverId, 1);
				throw new RedirectException(RedirectException.SERVER_NOT_FOUND,
						"choiceServer: not found session for serverId=" + serverId);
			}
		}
		var socket = directService.GetSocket(ps.getSessionId());
		if (socket == null || socket.isClosed()) {
			if (!providerApp.isStartLast()) {
				throw new IllegalStateException("choiceServer: not after startLast for module="
						+ module.getFullName() + ", serverId=" + serverId);
			}
			directService.waitDirectServerReady(serverId, 120_000);
			ps = directService.providerByServerId.get(serverId);
			socket = ps != null ? directService.GetSocket(ps.getSessionId()) : null;
			if (socket == null || socket.isClosed()) {
				if (orOtherServer)
					return choiceHash(module, serverId, 1);
				throw new RedirectException(RedirectException.SERVER_NOT_FOUND,
						"choiceServer: not found socket for serverId=" + serverId);
			}
		}
		return socket;
	}

	public @Nullable AsyncSocket choiceHash(IModule module, int hash, int dataConcurrentLevel) {
		var subscribes = providerApp.zeze.requireServiceManager().getSubscribeStates();
		var serviceName = ProviderDistribute.makeServiceName(providerApp.serverServiceNamePrefix, module.getId());

		var servers = subscribes.get(serviceName);
		if (servers == null) {
			throw new RedirectException(RedirectException.SERVER_NOT_FOUND,
					"choiceHash: not found service for serviceName=" + serviceName);
		}

		var serviceInfo = providerApp.requireDistribute().choiceHash(servers, hash, dataConcurrentLevel);
		if (serviceInfo == null) {
			throw new RedirectException(RedirectException.SERVER_NOT_FOUND,
					"choiceHash: not found server for serviceName=" + serviceName + ", hash=" + hash
							+ ", conc=" + dataConcurrentLevel);
		}

		if (serviceInfo.getServiceIdentity().equals(String.valueOf(providerApp.zeze.getConfig().getServerId())))
			return null;

		AsyncSocket socket;
		var service = providerApp.requireProviderDirectService();
		var ps = (ProviderModuleState)servers.getLocalStates().get(serviceInfo.getServiceIdentity());
		if (ps != null && (socket = service.GetSocket(ps.sessionId)) != null && !socket.isClosed())
			return socket;

		// conc<=1 时目标不可达则改投任意存活 provider；依赖本地态的方法应声明 conc>1 以显式失败。
		if (dataConcurrentLevel <= 1) {
			servers.lock();
			try {
				for (int i = 0, n = servers.getLocalStates().size(); i < n; i++) {
					var e = servers.getNextStateEntry();
					if (e == null)
						break;
					socket = service.GetSocket(((ProviderModuleState)e.getValue()).sessionId);
					if (socket != null && !socket.isClosed())
						return socket;
				}
			} finally {
				servers.unlock();
			}
		}

		throw new RedirectException(RedirectException.SERVER_NOT_FOUND,
				"choiceHash: not found socket for serviceName=" + serviceName + ", hash=" + hash
						+ ", conc=" + dataConcurrentLevel + ", serverId=" + serviceInfo.getServiceIdentity()
						+ ", count=" + servers.getLocalStates().size());
	}

	private static void addMiss(ModuleRedirectAllResult miss, int i,
								@SuppressWarnings("SameParameterValue") long rc) {
		miss.Argument.getHashes().put(i, new BModuleRedirectAllHash.Data(rc, null));
	}

	private static void addTransmits(LongHashMap<ModuleRedirectAllRequest> transmits, long provider, int index,
									 ModuleRedirectAllRequest req) {
		var exist = transmits.get(provider);
		if (exist == null) {
			exist = new ModuleRedirectAllRequest();
			exist.Argument.setModuleId(req.Argument.getModuleId());
			exist.Argument.setHashCodeConcurrentLevel(req.Argument.getHashCodeConcurrentLevel());
			exist.Argument.setMethodFullName(req.Argument.getMethodFullName());
			exist.Argument.setSourceProvider(req.Argument.getSourceProvider());
			exist.Argument.setSessionId(req.Argument.getSessionId());
			exist.Argument.setParams(req.Argument.getParams());
			exist.Argument.setVersion(req.Argument.getVersion());
			transmits.put(provider, exist);
		}
		exist.Argument.getHashCodes().add(index);
	}

	public <T extends RedirectResult> @Nullable RedirectAllFuture<T> redirectAll(IModule module,
																	   ModuleRedirectAllRequest req,
																	   RedirectAllContext<T> ctx) {
		var future = ctx.getFuture();
		var arg = req.Argument;
		var directService = providerApp.requireProviderDirectService();
		if (arg.getHashCodeConcurrentLevel() <= 0) {
			directService.tryRemoveManualContext(arg.getSessionId());
			return future;
		}

		var transmits = new LongHashMap<ModuleRedirectAllRequest>(); // <sessionId, request>
		var miss = new ModuleRedirectAllResult();
		var serviceName = ProviderDistribute.makeServiceName(arg.getServiceNamePrefix(), arg.getModuleId());
		var distribute = providerApp.requireDistribute();
		var consistent = distribute.getConsistentHash(serviceName);
		var providers = providerApp.zeze.requireServiceManager().getSubscribeStates().get(serviceName);
		var localServiceIdentity = String.valueOf(providerApp.zeze.getConfig().getServerId());
		for (int i = 0; i < arg.getHashCodeConcurrentLevel(); ++i) {
			if (providers == null) {
				addMiss(miss, i, Procedure.ProviderNotExist);
				continue;
			}
			var target = distribute.choiceDataIndex(providers, consistent, i,
					arg.getHashCodeConcurrentLevel());
			if (target == null) {
				addMiss(miss, i, Procedure.ProviderNotExist);
				continue;
			}
			if (target.getServiceIdentity().equals(localServiceIdentity)) {
				addTransmits(transmits, 0, i, req);
				continue; // loop-back
			}
			var localState = providers.getLocalStates().get(target.getServiceIdentity());
			if (localState == null) {
				addMiss(miss, i, Procedure.ProviderNotExist);
				continue; // not ready
			}
			addTransmits(transmits, ((ProviderModuleState)localState).sessionId, i, req);
		}

		// 转发给provider
		for (var it = transmits.iterator(); it.moveToNext(); ) {
			var sessionId = it.key();
			var request = it.value();
			var socket = directService.GetSocket(sessionId);
			if (socket == null || !request.Send(socket)) {
				if (sessionId == 0) { // loop-back. sessionId=0应该不可能是有效的socket session,代表自己
					try {
						var factoryHandle = directService.findProtocolFactoryHandle(request.getTypeId());
						if (factoryHandle == null)
							throw new IllegalStateException("missing factoryHandle for typeId=" + request.getTypeId());
						// 为了完整支持事务重置传入的协议，这里需要编码一次。
						var bb = ByteBuffer.Allocate(32);
						request.encode(bb);
						directService.dispatchProtocol(request.getTypeId(), bb, factoryHandle, null);
					} catch (Exception e) {
						logger.error("", e);
					}
				} else {
					for (var hashIndex : request.Argument.getHashCodes()) {
						miss.Argument.getHashes().put(hashIndex,
								new BModuleRedirectAllHash.Data(Procedure.ErrorSendFail, null));
					}
				}
			}
		}

		// 没有转发成功的provider的hash分组，马上报告结果。
		if (!miss.Argument.getHashes().isEmpty()) {
			miss.Argument.setModuleId(arg.getModuleId());
			miss.Argument.setMethodFullName(arg.getMethodFullName());
			miss.Argument.setSourceProvider(arg.getSourceProvider()); // not used
			miss.Argument.setSessionId(arg.getSessionId());
			miss.Argument.setServerId(0); // 在这里没法知道逻辑服务器id，错误报告就不提供这个了。
			miss.setResultCode(ModuleRedirect.ResultCodeLinkdNoProvider);
			try {
				var factoryHandle = directService.findProtocolFactoryHandle(miss.getTypeId());
				if (factoryHandle == null)
					throw new IllegalStateException("missing factoryHandle for typeId=" + miss.getTypeId());
				var bb = ByteBuffer.Allocate(32);
				miss.encode(bb);
				directService.dispatchProtocol(miss.getTypeId(), bb, factoryHandle, null);
			} catch (Exception e) {
				logger.error("", e);
			}
		}
		return future;
	}

	public <T extends @Nullable Object> RedirectFuture<T> runFuture(@Nullable TransactionLevel level,
													Func0<RedirectFuture<T>> func) {
		return runFuture(level, func, "RedirectLoopBack");
	}

	public <T extends @Nullable Object> RedirectFuture<T> runFuture(@Nullable TransactionLevel level,
													Func0<RedirectFuture<T>> func,
													String actionName) {
		Transaction t;
		if (level == TransactionLevel.None || (t = Transaction.getCurrent()) != null && t.isRunning()) {
			try {
				// Func0 声明为可空边界，但此处调用方约定返回非空 future。
				//noinspection DataFlowIssue
				return func.call();
			} catch (Exception e) {
				var f = new RedirectFuture<T>();
				f.setException(e);
				return f;
			}
		}

		var future = new RedirectFuture<T>();
		TaskSpec.ofAction(() -> runFutureInTransaction(level, func, actionName, future)).name(actionName).runNow();
		return future;
	}

	private <T extends @Nullable Object> void runFutureInTransaction(@Nullable TransactionLevel level,
			Func0<RedirectFuture<T>> func, String actionName, RedirectFuture<T> future) {
		// 本体立即在独立事务运行，候选结果只在最终提交成功后关联到外层future。
		// Procedure.call内部可重做，不能让已回滚轮次的成功值抢先完成外层future。
		var candidate = new OutObject<RedirectFuture<T>>();
		var failure = new OutObject<Throwable>();
		try {
			var rc = providerApp.zeze.newProcedure(() -> {
				candidate.value = null;
				failure.value = null;
				try {
					var called = func.call();
					if (called == null)
						throw new IllegalStateException("redirect loop-back returned null future");
					candidate.value = called;
				} catch (Throwable e) {
					failure.value = e;
					throw Task.forceThrow(e);
				}
				return Procedure.Success;
			}, actionName, level).call();
			var resultFuture = candidate.value;
			if (rc == Procedure.Success && resultFuture != null)
				resultFuture.onSuccess(future::setResult).onFail(future::setException);
			else if (rc == Procedure.Success)
				future.setException(new RedirectException(RedirectException.LOCAL_EXECUTION,
						"redirect loop-back returned null future"));
			else
				future.setException(failure.value != null ? failure.value
						: new RedirectException(RedirectException.LOCAL_EXECUTION,
								"redirect loop-back transaction failed: " + rc));
		} catch (Throwable e) {
			future.setException(e);
		}
	}

	public void runVoid(@Nullable TransactionLevel level, Action0 action) {
		runVoid(level, action, "RedirectLoopBack");
	}

	/**
	 * void redirect 的远程发送（at-most-once，失败不重试并记录带方法名的错误日志）。
	 */
	@SuppressWarnings("MethodMayBeStatic")
	public void sendVoid(@Nullable AsyncSocket so, Rpc<?, ?> p, String methodFullName) {
		if (!p.Send(so, null))
			logger.error("redirect send fail: method={}, socket={}", methodFullName, so);
	}

	public void runVoid(@Nullable TransactionLevel level, Action0 action, String actionName) {
		Transaction t;
		if (level == TransactionLevel.None || (t = Transaction.getCurrent()) != null && t.isRunning()) {
			try {
				action.run();
			} catch (Exception e) {
				logger.error("", e);
			}
			return;
		}

		// 由于此方法用于loop-back的redirect,所以这里不能whileCommit时执行,否则会死锁等待
		TaskSpec.ofProcedure(providerApp.zeze.newProcedure(() -> {
			action.run();
			return Procedure.Success;
		}, actionName, level)).runNow();
	}
}
