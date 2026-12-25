package Zeze.Arch;

import java.util.concurrent.atomic.LongAdder;
import Zeze.Arch.Beans.BSend;
import Zeze.Builtin.Provider.AnnounceLinkInfo;
import Zeze.Builtin.Provider.BKick;
import Zeze.Builtin.Provider.BLoad;
import Zeze.Builtin.Provider.Dispatch;
import Zeze.Builtin.Provider.Kick;
import Zeze.Builtin.Provider.Send;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.FamilyClass;
import Zeze.Net.Protocol;
import Zeze.Util.TaskSpec;
import Zeze.Net.ProtocolHandle;
import Zeze.Net.Rpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.ServiceManager.BEditService;
import Zeze.Services.ServiceManager.BServiceInfo;
import Zeze.Services.ServiceManager.BSubscribeArgument;
import Zeze.Services.ServiceManager.BSubscribeInfo;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.OutObject;
import Zeze.Util.TransactionLevelAnnotation;
import Zeze.Util.ZezeCounter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Provider 协议实现基类：处理客户端协议的 Dispatch 派发、过载熔断应答与 Kick 发送。
 */
public abstract class ProviderImplement extends AbstractProviderImplement {
	protected static final Logger logger = LogManager.getLogger(ProviderImplement.class);
	private static final ThreadLocal<@Nullable Dispatch> localDispatch = new ThreadLocal<>();

	protected @Nullable ProviderApp providerApp;

	protected final ProviderApp requireProviderApp() {
		var app = providerApp;
		if (app == null)
			throw new IllegalStateException("provider is not attached to an application");
		return app;
	}
	private volatile int controlKick = BKick.eControlClose;
	private final LongAdder busyParseFailures = new LongAdder();
	private volatile long lastBusyParseWarnTime;

	public void setControlKick(int control) {
		controlKick = control;
	}

	public abstract @Nullable LoadBase getLoad();

	public abstract void stop() throws Exception;

	public static @Nullable Dispatch localDispatch() {
		return localDispatch.get();
	}

	/**
	 * 注册本 Provider 的静/动态模块服务，并订阅 Linkd 与直连发现服务。
	 * 调用方不能持有 ProviderApp 锁。仅在组装请求时加锁，等待 SM 应答时允许回投读取模块。
	 */
	public void registerModulesAndSubscribeLinkd() {
		var app = requireProviderApp();
		var sm = app.zeze.requireServiceManager();
		var identity = String.valueOf(app.zeze.getConfig().getServerId());
		var appMainVersion = app.zeze.getConfig().getAppMainVersion();
		var edit = new BEditService();
		var sub = new BSubscribeArgument();
		app.lock();
		try {
			for (var it = app.staticBinds.iterator(); it.moveToNext(); ) {
				edit.getAdd().add(new BServiceInfo(app.serverServiceNamePrefix + it.key(), identity, appMainVersion,
						app.directIp, app.directPort));
			}
			for (var it = app.dynamicModules.iterator(); it.moveToNext(); ) {
				edit.getAdd().add(new BServiceInfo(app.serverServiceNamePrefix + it.key(), identity, appMainVersion,
						app.directIp, app.directPort));
			}
			for (var it = app.modules.iterator(); it.moveToNext(); )
				sub.subs.add(new BSubscribeInfo(app.serverServiceNamePrefix + it.key(), appMainVersion));
		} finally {
			app.unlock();
		}
		sub.subs.add(new BSubscribeInfo(app.linkdServiceName, 0)); // link 服务没有使用版本号。
		sm.editService(edit);
		sm.subscribeServices(sub);
	}

	public static void sendKick(@Nullable AsyncSocket sender, long linkSid, int code, String desc) {
		sendKick(sender, linkSid, code, desc, BKick.eControlClose);
	}

	public static void sendKick(@Nullable AsyncSocket sender, long linkSid, int code, String desc,
								int control) {
		if (!AsyncSocket.ENABLE_PROTOCOL_LOG) {
			logger.info("sendKick[{}]: linkSid={}, code={}, desc={}",
				sender != null ? sender.getSessionId() : null, linkSid, code, desc);
		}
		new Kick(new BKick.Data(linkSid, code, desc, control)).Send(sender);
	}

	@SuppressWarnings("MethodMayBeStatic")
	public ProviderUserSession newSession(Dispatch p) {
		return new ProviderUserSession(p);
	}

	@TransactionLevelAnnotation(Level = TransactionLevel.None)
	@Override
	protected long ProcessDispatch(Dispatch p) {
		var sender = p.getSender();
		var arg = p.Argument;
		var linkSid = arg.getLinkSid();
		var typeId = arg.getProtocolType();
		Protocol<?> p2 = null;

		// 先检查是否未知协议
		var factoryHandle = requireProviderApp().providerService.findProtocolFactoryHandle(typeId);
		if (factoryHandle == null) {
			sendKick(sender, linkSid, BKick.ErrorProtocolUnknown, "unknown protocol: " + typeId, controlKick);
			return Procedure.LogicError;
		}

		// 根据负载和协议级别处理熔断
		var load = getLoad();
		if (load != null) {
			var overload = load.getOverload().getOverload();
			if (overload != BLoad.eWorkFine) {
				if (overload == BLoad.eThreshold && factoryHandle.CriticalLevel == Protocol.eSheddable ||
					overload == BLoad.eOverload && factoryHandle.CriticalLevel != Protocol.eCriticalPlus) {
					var pdata = arg.getProtocolData();
					// 客户端可控字节流含变长编码，统一 try/catch 避免畸形帧解析异常刷错。
					var sessionId = 0L;
					var replyBusy = false;
					try {
						var bb = pdata.Wrap();
						var header = bb.ReadUInt();
						if ((header & FamilyClass.FamilyClassMask) == FamilyClass.Request) {
							if ((header & FamilyClass.BitResultCode) != 0)
								bb.SkipLong(); // resultCode
							sessionId = bb.ReadLong();
							replyBusy = true;
						}
					} catch (Exception e) {
						// 畸形帧跳过 Busy 应答并限频告警。
						busyParseFailures.increment();
						var now = System.currentTimeMillis();
						if (now - lastBusyParseWarnTime >= 1000) {
							lastBusyParseWarnTime = now;
							logger.warn("busy-reply parse fail: count={} linkSid={} typeId={}",
									busyParseFailures.sumThenReset(), linkSid, typeId, e);
						}
					}
					if (replyBusy) {
						// 简单构造并回复该RPC
						var bb = ByteBuffer.Allocate(24);
						bb.WriteInt4s(Protocol.getModuleId(typeId), Protocol.getProtocolId(typeId));
						int saveSize = bb.BeginWriteWithSize4();
						bb.WriteUInt(FamilyClass.Response | FamilyClass.BitResultCode);
						bb.WriteLong(Procedure.Busy);
						bb.WriteLong(sessionId);
						EmptyBean.instance.encode(bb);
						bb.EndWriteWithSize4(saveSize);
						var busyData = new Binary(bb);
						ZezeCounter.instance.addSendSize(typeId, busyData.size()); // 内层协议在包装点归因
						var pSend = new Send(new BSend(typeId, busyData));
						pSend.Argument.getLinkSids().add(linkSid);
						pSend.Send(sender);
					}
					return 0;
				}
			}
		}

		try {
			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			localDispatch.set(p);
			int psize = arg.getProtocolData().size();
			var session = newSession(p);
			var service = sender != null ? sender.getService() : null;
			var zeze = service != null ? service.getZeze() : null;
			var txn = Transaction.getCurrent();
			if (txn == null && zeze != null && factoryHandle.Level != TransactionLevel.None) {
				var outProtocol = new OutObject<Protocol<?>>();
				// 从协议头首 uint 区分响应族以确定过程名。
				var header = ByteBuffer.Wrap(arg.getProtocolData()).ReadUInt();
				var procName = factoryHandle.Class.getName()
						+ ((header & FamilyClass.FamilyClassMask) == FamilyClass.Response ? ":Response" : "");
				var r = TaskSpec.ofProcedureOut(zeze.newProcedure(() -> { // 创建存储过程并且在当前线程中调用。
						var factory = factoryHandle.Factory;
						if (factory == null)
							throw new IllegalStateException("ProtocolFactoryHandle.Factory is null: " + typeId);
						var p3 = factory.create();
						p3.decode(ByteBuffer.Wrap(arg.getProtocolData()));
						p3.setSender(sender);
						p3.setUserState(session);
						var isRpcResponse = !p3.isRequest();
						if (AsyncSocket.ENABLE_PROTOCOL_LOG && AsyncSocket.canLogProtocol(p3.getTypeId())
							&& outProtocol.value == null) { // redo后不再输出日志
							var roleId = session.getRoleId();
							if (roleId == null)
								roleId = -arg.getLinkSid();
							AsyncSocket.log("Recv", roleId, arg.getOnlineSetName(), p3);
						}
						outProtocol.value = p3;
						Transaction.whileCommit(() -> arg.setProtocolData(Binary.Empty)); // 这个字段不再需要读了,避免ProviderUserSession引用太久,置空
						if (isRpcResponse)
							return processRpcResponse(p3);
						// protocol or rpc request
						@SuppressWarnings("unchecked")
						var handler = (ProtocolHandle<Protocol<?>>)factoryHandle.Handle;
						return handler != null ? handler.handle(p3) : Procedure.NotImplement;
					}, procName, factoryHandle.Level), outProtocol, (from, code) -> {
					// from==null 说明 decode 阶段失败，回退发 ErrorDecode kick。
					if (from != null)
						session.tryRespondErrorNow(from, code);
					else
						sendKick(sender, linkSid, BKick.ErrorDecode, "decode fail");
				}).call();				if (timeBegin != 0) // 统计禁用时零开销
					ZezeCounter.instance.addRecvSizeTime(typeId, factoryHandle.Class,
							Protocol.HEADER_SIZE + psize, System.nanoTime() - timeBegin);
				return r;
			}

			var factory = factoryHandle.Factory;
			if (factory == null)
				throw new IllegalStateException("ProtocolFactoryHandle.Factory is null: " + typeId);
			p2 = factory.create();
			p2.decode(ByteBuffer.Wrap(arg.getProtocolData()));
			p2.setSender(sender);
			p2.setUserState(session);
			if (AsyncSocket.ENABLE_PROTOCOL_LOG && AsyncSocket.canLogProtocol(typeId)) {
				var roleId = session.getRoleId();
				if (roleId == null)
					roleId = -linkSid;
				AsyncSocket.log("Recv", roleId, arg.getOnlineSetName(), p2);
			}
			var isRpcResponse = !p2.isRequest();
			if (txn != null) { // 已经在事务中，嵌入执行。此时忽略p2的NoProcedure配置。
				txn.runWhileCommit(() -> arg.setProtocolData(Binary.Empty)); // 这个字段不再需要读了,避免ProviderUserSession引用太久,置空
			} else // 应用框架不支持事务或者协议配置了"不需要事务”
				arg.setProtocolData(Binary.Empty); // 这个字段不再需要读了,避免ProviderUserSession引用太久,置空
			var p3 = p2;
			var r = TaskSpec.ofFunc(() -> {
				if (isRpcResponse)
					return processRpcResponse(p3);
				// protocol or rpc request
				@SuppressWarnings("unchecked")
				var handler = (ProtocolHandle<Protocol<?>>)factoryHandle.Handle;
				return handler != null ? handler.handle(p3) : Procedure.NotImplement;
			}, p3, session::tryRespondErrorNow).call();
			ZezeCounter.instance.addRecvSizeTime(typeId, factoryHandle.Class,
					Protocol.HEADER_SIZE + psize, System.nanoTime() - timeBegin);
			return r;
		} catch (Exception ex) {
			var desc = "ProcessDispatch(" + (p2 != null ? p2.getClass().getName() : typeId) + ") exception:";
			logger.error(desc, ex);
			sendKick(sender, linkSid, BKick.ErrorProtocolException, desc + ' ' + ex);
			return Procedure.Success;
		} finally {
			localDispatch.remove();
		}
	}

	private long processRpcResponse(Protocol<?> p3) throws Exception {
		var res = (Rpc<?, ?>)p3;
		var service = requireProviderApp().providerService;
		// 事务 redo 时上下文消费只执行一次，首轮结果缓存到当前事务并校验 typeId 与原连接。
		var txn = Transaction.getCurrent();
		Rpc<?, ?> context = txn != null
			? txn.resolveOnce(service, res.getSessionId(),
				sid -> Rpc.removeRpcContextChecked(service, sid, res))
			: Rpc.removeRpcContextChecked(service, res.getSessionId(), res);
		if (context == null) {
			logger.warn("rpc response: lost context, maybe timeout. {}", p3);
			return Procedure.Unknown;
		}
		return res.setupRpcResponseContext(context).setFutureResultOrCallHandle();
	}

	@Override
	protected long ProcessAnnounceLinkInfo(AnnounceLinkInfo protocol) {
		if (!AsyncSocket.ENABLE_PROTOCOL_LOG) {
			logger.info("AnnounceLinkInfo[{}]: {}",
				protocol.requireSender().getSessionId(), AsyncSocket.toStr(protocol.Argument));
		}
		return Procedure.Success;
	}
}
