package Zeze.Game;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.AppBase;
import Zeze.Application;
import Zeze.Arch.Beans.BSend;
import Zeze.Arch.Gen.GenModule;
import Zeze.Arch.ProviderApp;
import Zeze.Arch.ProviderImplement;
import Zeze.Arch.ProviderService;
import Zeze.Arch.ProviderUserSession;
import Zeze.Arch.RedirectToServer;
import Zeze.Builtin.Game.Online.BAny;
import Zeze.Builtin.Game.Online.BDelayLogoutCustom;
import Zeze.Builtin.Game.Online.BLink;
import Zeze.Builtin.Game.Online.BLocal;
import Zeze.Builtin.Game.Online.BNotify;
import Zeze.Builtin.Game.Online.BOnline;
import Zeze.Builtin.Game.Online.BOnlineShared;
import Zeze.Builtin.Game.Online.BReliableNotify;
import Zeze.Builtin.Game.Online.Login;
import Zeze.Builtin.Game.Online.Logout;
import Zeze.Builtin.Game.Online.ReLogin;
import Zeze.Builtin.Game.Online.ReliableNotifyConfirm;
import Zeze.Builtin.Game.Online.SReliableNotify;
import Zeze.Builtin.Game.Online.tOnline;
import Zeze.Builtin.Game.Online.tOnlineShared;
import Zeze.Builtin.Game.Online.tRoleOfflineTimers;
import Zeze.Builtin.Game.Online.tRoleTimers;
import Zeze.Builtin.Game.Online.tlocal;
import Zeze.Builtin.Provider.BBroadcast;
import Zeze.Builtin.Provider.BKick;
import Zeze.Builtin.Provider.BModule;
import Zeze.Builtin.Provider.Broadcast;
import Zeze.Builtin.Provider.CheckLinkSession;
import Zeze.Builtin.Provider.Send;
import Zeze.Builtin.Provider.SetUserState;
import Zeze.Builtin.ProviderDirect.Transmit;
import Zeze.Collections.BeanFactory;
import Zeze.Component.TimerContext;
import Zeze.Component.TimerHandle;
import Zeze.Component.TimerRole;
import Zeze.Component.TimerSpec;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Protocol;
import Zeze.Net.ProtocolHandle;
import Zeze.Net.Rpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TableWalkHandle;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLevel;
import Zeze.Transaction.TypedSerializable;
import Zeze.Util.EventDispatcher;
import Zeze.Util.IntHashMap;
import Zeze.Util.LongHashSet;
import Zeze.Util.LongList;
import Zeze.Util.OutObject;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.DaemonTimer;
import Zeze.Util.TaskSpec;
import Zeze.Util.TransactionLevelAnnotation;
import Zeze.Util.ZezeCounter;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Game 版角色在线模块：维护角色两级在线状态、本地登录数据、可靠通知、transmit 分发与多 OnlineSet，并按 link 分组向客户端发送协议。
 */
public class Online extends AbstractOnline {
	protected static final Logger logger = LogManager.getLogger(Online.class);
	protected static final BeanFactory beanFactory = new BeanFactory();

	public final ProviderApp providerApp;
	private final AtomicLong loginTimes = new AtomicLong();
	private final TimerRole timerRole;

	private final EventDispatcher loginEvents;
	private final EventDispatcher reloginEvents;
	private final EventDispatcher logoutEvents;
	private final EventDispatcher localRemoveEvents;
	private final EventDispatcher linkBrokenEvents;

	private volatile long localActiveTimeout = 600 * 1000; // 活跃时间超时。
	private static final long LOCAL_CHECK_PERIOD = 600 * 1000; // 检查间隔
	private final DaemonTimer verifyLocalDaemon = new DaemonTimer("Game.Online.verifyLocal", LOCAL_CHECK_PERIOD, this::verifyLocal);
	private final AtomicInteger verifyLocalCount = new AtomicInteger();
	private final AtomicBoolean logoutDelayConfigWarned = new AtomicBoolean();

	private final ConcurrentHashMap<String, TransmitAction> transmitActions = new ConcurrentHashMap<>();

	public ProviderApp getProviderApp() {
		return providerApp;
	}

	public void setLocalActiveTimeout(long timeout) {
		lock();
		try {
			localActiveTimeout = timeout;
		} finally {
			unlock();
		}
	}

	public void setLocalCheckPeriod(long period) {
		lock();
		try {
			if (period <= 1)
				throw new IllegalArgumentException();
			verifyLocalDaemon.setPeriodMs(period); // 下一次续约生效
		} finally {
			unlock();
		}
	}

	@FunctionalInterface
	public interface TransmitAction {
		/**
		 * @param sender 查询发起者，结果发送给他
		 * @param target 查询目标角色
		 * @return 按普通事务处理过程返回值处理
		 */
		long call(long sender, long target, @Nullable Binary parameter) throws Exception;
	}

	protected static Online create(AppBase app) {
		return GenModule.createRedirectModule(Online.class, app);
	}

	public static void register(Class<? extends TypedSerializable> cls) {
		beanFactory.register(cls);
	}

	public static long getSpecialTypeIdFromBean(TypedSerializable bean) {
		return bean.typeId();
	}

	public static Bean createBeanFromSpecialTypeId(long typeId) {
		return beanFactory.createBeanFromSpecialTypeId(typeId);
	}

	public TimerRole getTimerRole() {
		return timerRole;
	}

	public String getOnlineSetName() {
		return multiInstanceName;
	}

	public tRoleTimers _tRoleTimers() {
		return _tRoleTimers;
	}

	public tRoleOfflineTimers _tRoleOfflineTimers() {
		return _tRoleOfflineTimers;
	}

	// load redirect 使用这个构造函数。
	protected Online(AppBase app) {
		super("", app.requireZeze().getConfig());
		var zeze = app.requireZeze();
		loginEvents = new EventDispatcher("Online.Login");
		reloginEvents = new EventDispatcher("Online.Relogin");
		logoutEvents = new EventDispatcher("Online.Logout");
		localRemoveEvents = new EventDispatcher("Online.Local.Remove");
		linkBrokenEvents = new EventDispatcher("Online.LinkBroken");

		providerApp = zeze.requireRedirect().providerApp;
		RegisterProtocols(providerApp.providerService);
		RegisterZezeTables(providerApp.zeze);
		timerRole = new TimerRole(this);
	}

	// 创建新的OnlineSet使用这个构造函数。独立OnlineSet不装载redirect子类。
	private Online(AppBase app, String name) {
		super(name, app.requireZeze().getConfig());
		loginEvents = new EventDispatcher("Online.Login");
		reloginEvents = new EventDispatcher("Online.Relogin");
		logoutEvents = new EventDispatcher("Online.Logout");
		localRemoveEvents = new EventDispatcher("Online.Local.Remove");
		linkBrokenEvents = new EventDispatcher("Online.LinkBroken");

		providerApp = app.requireZeze().requireRedirect().providerApp;
		RegisterZezeTables(providerApp.zeze);
		timerRole = new TimerRole(this);
	}

	/**
	 * 创建新的在线集合，必须在App.Start流程中，紧接着默认Online的创建，马上创建其他的在线集合。
	 * 必须在Application.start()之前调用，以保证这里创建的Table能被open。
	 *
	 * @param name 在线集合名字
	 * @return 返回新建的在线集合实例。返回值可以保存下来。
	 */
	protected Online createOnlineSet(AppBase app, String name) throws Exception {
		if (name.isEmpty())
			throw new IllegalArgumentException("empty name");
		if (this != getProviderWithOnline().getOnline())
			throw new IllegalStateException("must be called by default online");
		var online = new Online(app, name);
		online.Initialize(app);
		return online;
	}

	public ProviderWithOnline getProviderWithOnline() {
		var impl = providerApp.providerImplement;
		if (impl == null)
			throw new IllegalStateException("ProviderApp is created without providerImplement");
		return (ProviderWithOnline)impl;
	}

	public @Nullable Online getOnline(@Nullable String name) {
		return getProviderWithOnline().getOnline(name);
	}

	// 优先获取上下文中的Online
	public Online getOnlineByContext() {
		var dispatch = ProviderImplement.localDispatch();
		var online = dispatch != null ? getProviderWithOnline().getOnline(dispatch.Argument.getOnlineSetName()) : null;
		return online != null ? online : this;
	}

	public void start() {
		var logoutDelay = providerApp.zeze.getConfig().getOnlineLogoutDelay();
		if (logoutDelay >= localActiveTimeout && logoutDelayConfigWarned.compareAndSet(false, true))
			logger.warn("OnlineLogoutDelay({}ms) >= localActiveTimeout({}ms): "
					+ "verifyLocal可能在重连宽限窗口内提前登出，请调整两者配比。", logoutDelay, localActiveTimeout);
		// default online 负责启动所有的online set。
		if (getProviderWithOnline().getOnline() == this) {
			providerApp.builtinModules.put(this.getFullName(), this);
			getProviderWithOnline().foreachOnline(online -> {
				if (online != this)
					online.start();
			});
		}
		verifyLocalDaemon.start(); // 幂等：stop后重新start即重启周期检查
	}

	private boolean processOffline(Long roleId, BLocal local, boolean serverStart) {
		var rc = providerApp.zeze.newProcedure(() -> procedureOffline(roleId, local, serverStart), "procedureOffline").call();
		if (rc != 0)
			logger.error("procedureOffline failed: onlineSet={}, roleId={}, serverStart={}, rc={}",
					getOnlineSetName(), roleId, serverStart, rc);
		return true; // continue walk
	}

	private long procedureOffline(Long roleId, BLocal local, boolean serverStart) throws Exception {
		var onlineShared = getOnlineShared(roleId);
		var account = onlineShared != null ? onlineShared.getAccount() : "";

		// 共享会话已结束或已换代时，只清除本地残留。
		if (onlineShared == null || onlineShared.getLink().getState() == eOffline
				|| local.getLoginVersion() != onlineShared.getLoginVersion()) {
			var ret = removeLocalAndTrigger(roleId, serverStart);
			if (ret != 0) {
				logger.info("processOffline({}): account={}, roleId={}, removeLocalAndTrigger={}",
						multiInstanceName, account, roleId, ret);
				return ret;
			}
			// 旧代本地数据仅清理自身，不修改已换代的共享会话。
			return 0;
		}

		// skip not owner: 仅仅检查LinkSid是不充分的。后面继续检查LoginVersion。
		var link = onlineShared.getLink();
		// local 里面的Link的State没有意义。
		var linkName = local.getLink().getLinkName();
		var linkSid = local.getLink().getLinkSid();
		if (!link.getLinkName().equals(linkName) || link.getLinkSid() != linkSid) {
			logger.info("processOffline({}): account={}, roleId={}, linkName={}, linkSid={} != linkName={}, linkSid={}",
					multiInstanceName, account, roleId, linkName, linkSid, link.getLinkName(), link.getLinkSid());
			return 0;
		}

		onlineShared.setLink(new BLink(link.getLinkName(), link.getLinkSid(), eLinkBroken));
		// local 在这个流程里面不需要setLink，如果是这个登录的，那么扇面已经删除（removeLocalAndTrigger），否则不需要修改。

		var ret = linkBrokenTrigger(account, roleId);
		// for shorter use
		logger.info("processOffline({}): account={}, roleId={}, linkName={}, linkSid={}, triggerEmbed={}",
				multiInstanceName, account, roleId, linkName, linkSid, ret);
		if (ret != 0)
			return ret;

		// see tryLogout
		// 如果玩家在延迟期间建立了新的登录，下面版本号判断会失败。
		if (onlineShared.getLink().getState() != eOffline && assignLogoutVersion(onlineShared)) {
			var ret2 = logoutTrigger(roleId, LogoutReason.LOGOUT);
			logger.info("processOffline: roleId={}, state={}, logoutTrigger={}",
					roleId, onlineShared.getLink().getState(), ret2);
			return ret2;
		}
		logger.info("processOffline: roleId={}, state={}, version.login/logoutVersion={}",
				roleId, onlineShared.getLink().getState(), onlineShared.getLoginVersion());
		return 0;
	}

	/**
	 * 启动过程自动调用。
	 */
	public void startAfter() {
		// default online 负责所有的online set。
		if (getProviderWithOnline().getOnline() == this) {
			getProviderWithOnline().foreachOnline(online -> {
				try {
					online._tlocal.walk((roleId, local) -> online.processOffline(roleId, local, true));
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			});
		}
	}

	/**
	 * 应用在开始停机前主动调用。
	 * 此时应用还是完整的环境。
	 */
	public void stopBefore() {
		// default online 负责所有的online set。
		if (getProviderWithOnline().getOnline() == this) {
			providerApp.providerService.setDisableChoiceFromLinks(true);
			getProviderWithOnline().foreachOnline(online -> {
				try {
					online._tlocal.walk((roleId, local) -> online.processOffline(roleId, local, false));
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			});
		}
	}

	public void stop() {
		// default online 负责停止所有的online set。
		if (getProviderWithOnline().getOnline() == this) {
			getProviderWithOnline().foreachOnline(online -> {
				if (online != this)
					online.stop();
			});
		}
		verifyLocalDaemon.stop(); // 锁外有界等待在飞一轮（预算=timeoutMs+5s）
	}

	@Override
	public void UnRegister() {
		UnRegisterProtocols(providerApp.providerService);
		UnRegisterZezeTables(providerApp.zeze);
	}

	public tlocal getTLocal() {
		return _tlocal;
	}

	public tOnline getTOnline() {
		return _tOnline;
	}

	public tOnlineShared getTOnlineShared() {
		return _tOnlineShared;
	}

	@SuppressWarnings("unchecked")
	public <T extends Bean> @Nullable T getUserData(long roleId) {
		var online = getOnline(roleId);
		return online != null ? (T)online.getUserData().getBean() : null;
	}

	@SuppressWarnings("unchecked")
	public <T extends Bean> @Nullable T getUserDataShared(long roleId) {
		var onlineShared = getOnlineShared(roleId);
		return onlineShared != null ? (T)onlineShared.getUserData().getBean() : null;
	}

	public @Nullable BOnline getOnline(long roleId) {
		var t = Transaction.getCurrent();
		if (t != null && t.isRunning())
			return _tOnline.get(roleId);
		return _tOnline.selectDirty(roleId);
	}

	public boolean isOnline(long roleId) {
		var onlineShared = getOnlineShared(roleId);
		return null != onlineShared && onlineShared.getLink().getState() == eLogined;
	}

	public @Nullable BOnlineShared getOnlineShared(long roleId) {
		var t = Transaction.getCurrent();
		if (t != null && t.isRunning())
			return _tOnlineShared.get(roleId);
		return _tOnlineShared.selectDirty(roleId);
	}

	public BOnline getOrAddOnline(long roleId) {
		return _tOnline.getOrAdd(roleId);
	}

	public BOnlineShared getOrAddOnlineShared(long roleId) {
		return _tOnlineShared.getOrAdd(roleId);
	}

	public @Nullable BOnline getLoginOnline(long roleId) {
		var onlineShared = getOnlineShared(roleId);
		return onlineShared != null && onlineShared.getLink().getState() == eLogined ? getOnline(roleId) : null;
	}

	public @Nullable BOnlineShared getLoginOnlineShared(long roleId) {
		var onlineShared = getOnlineShared(roleId);
		return onlineShared != null && onlineShared.getLink().getState() == eLogined ? onlineShared : null;
	}

	public int getState(long roleId) {
		var onlineShared = getOnlineShared(roleId);
		return onlineShared != null ? onlineShared.getLink().getState() : eOffline;
	}

	public <T extends Bean> void setUserData(long roleId, T data) {
		getOrAddOnline(roleId).getUserData().setBean(data);
	}

	public int getLocalCount() {
		return verifyLocalCount.get();
	}

	public int getLocalDatabaseSize() {
		return (int)_tlocal.getDatabaseSize();
	}

	public int getLocalDatabaseSizeApproximation() {
		return (int)_tlocal.getDatabaseSizeApproximation();
	}

	public long walkLocal(TableWalkHandle<Long, BLocal> walker) throws Exception {
		return _tlocal.walk(walker);
	}

	public long getLoginTimes() {
		return loginTimes.get();
	}

	// 登录事件
	public EventDispatcher getLoginEvents() {
		return loginEvents;
	}

	public EventDispatcher getLinkBrokenEvents() {
		return linkBrokenEvents;
	}

	// 断线重连事件
	public EventDispatcher getReloginEvents() {
		return reloginEvents;
	}

	// 登出事件
	public EventDispatcher getLogoutEvents() {
		return logoutEvents;
	}

	// 角色从本机删除事件
	public EventDispatcher getLocalRemoveEvents() {
		return localRemoveEvents;
	}

	public ConcurrentHashMap<String, TransmitAction> getTransmitActions() {
		return transmitActions;
	}

	private BLocal getLoginLocal(long roleId) {
		var bLocal = _tlocal.get(roleId);
		if (bLocal == null || bLocal.getLoginVersion() != getOrAddOnlineShared(roleId).getLoginVersion())
			throw new IllegalStateException("roleId not online or invalid version. " + roleId);
		return bLocal;
	}

	// 非抛异常且不建行的本地登录查询，版本号落后于 shared 时返回 null。
	private @Nullable BLocal tryGetLoginLocal(long roleId) {
		var bLocal = _tlocal.get(roleId);
		if (bLocal == null)
			return null;
		var onlineShared = getOnlineShared(roleId);
		return onlineShared != null && bLocal.getLoginVersion() == onlineShared.getLoginVersion() ? bLocal : null;
	}

	private final ConcurrentHashMap<Long, Long> localActiveTimes = new ConcurrentHashMap<>();

	private void putLocalActiveTime(long roleId) {
		localActiveTimes.put(roleId, System.currentTimeMillis());
	}

	private void removeLocalActiveTime(long roleId) {
		localActiveTimes.remove(roleId);
	}

	public void setLocalActiveTimeIfPresent(long roleId) {
		localActiveTimes.computeIfPresent(roleId, (k, v) -> System.currentTimeMillis());
	}

	public <T extends Bean> void setLocalBean(long roleId, String key, T bean) {
		setLocalBean(getLoginLocal(roleId), key, bean);
	}

	private <T extends Bean> void setLocalBean(BLocal bLocal, String key, T bean) {
		beanFactory.register(bean);
		var bAny = new BAny();
		bAny.getAny().setBean(bean);
		bLocal.getDatas().put(key, bAny);
	}

	public void removeLocalBean(long roleId, String key) {
		var bLocal = _tlocal.get(roleId);
		if (bLocal != null)
			bLocal.getDatas().remove(key);
	}

	@SuppressWarnings("unchecked")
	public <T extends Bean> @Nullable T getLocalBean(long roleId, String key) {
		var bLocal = _tlocal.get(roleId);
		if (bLocal == null)
			return null;
		var data = bLocal.getDatas().get(key);
		if (data == null)
			return null;
		return (T)data.getAny().getBean();
	}

	@SuppressWarnings("unchecked")
	public <T extends Bean> T getOrAddLocalBean(long roleId, String key, T defaultHint) {
		var bLocal = getLoginLocal(roleId);
		var data = bLocal.getDatas().getOrAdd(key);
		var bean = data.getAny().getBean();
		if (bean.getClass() == defaultHint.getClass())
			return (T)bean;
		data.getAny().setBean(defaultHint);
		return defaultHint;
	}

	private long removeLocalAndTrigger(long roleId) throws Exception {
		return removeLocalAndTrigger(roleId, false);
	}

	private long removeLocalAndTrigger(long roleId, boolean notVerifyCount) throws Exception {
		var arg = new LocalRemoveEventArgument(roleId, _tlocal.get(roleId));
		if (arg.local != null) {
			_tlocal.remove(roleId); // remove first
			if (!notVerifyCount)
				Transaction.whileCommit(verifyLocalCount::decrementAndGet);
			Transaction.whileCommit(() -> removeLocalActiveTime(roleId));

			var ret = localRemoveEvents.triggerEmbed(this, arg);
			if (ret != 0)
				return ret;
			localRemoveEvents.triggerProcedure(providerApp.zeze, this, arg);
			Transaction.whileCommit(() -> localRemoveEvents.triggerThread(providerApp.zeze, this, arg, roleId));
		}
		return 0;
	}

	/**
	 * 返回登出版本号，
	 *
	 * @param roleId roleId
	 * @return null if not offline
	 */
	public @Nullable Long getLogoutVersion(long roleId) {
		var onlineShared = getOnlineShared(roleId);
		if (onlineShared == null)
			return 0L;
		if (onlineShared.getLink().getState() != eOffline)
			return null;
		return onlineShared.getLogoutVersion();
	}

	/**
	 * 返回登录版本号。
	 *
	 * @param roleId roleId
	 * @return null if not login
	 */
	public @Nullable Long getLoginVersion(long roleId) {
		var onlineShared = getLoginOnlineShared(roleId);
		return onlineShared != null ? onlineShared.getLoginVersion() : null;
	}

	/**
	 * 返回本进程局部登录数据里面的版本号。
	 *
	 * @param roleId roleId
	 * @return null if not found in local
	 */
	public @Nullable Long getLocalLoginVersion(long roleId) {
		var local = _tlocal.get(roleId);
		return local != null ? local.getLoginVersion() : null;
	}

	public boolean isLogin(long roleId) {
		return getLoginOnline(roleId) != null;
	}

	private static boolean assignLogoutVersion(BOnlineShared online) {
		if (online.getLoginVersion() == online.getLogoutVersion())
			return false;
		online.setLogoutVersion(online.getLoginVersion());
		return true;
	}

	private long logoutTrigger(long roleId, LogoutReason logoutReason) throws Exception {
		var onlineShared = getOrAddOnlineShared(roleId);
		var link = onlineShared.getLink();
		onlineShared.setLink(new BLink(link.getLinkName(), link.getLinkSid(), eOffline));
		// local 在这个流程里面不需要setLink，如果是这个登录的，那么扇面已经删除（removeLocalAndTrigger），否则不需要修改。

		// 提交后通知旧服，让清理事务读到已提交的登出状态。
		var oldServerId = getOrAddOnline(roleId).getServerId();
		Transaction.whileCommit(() -> tryRedirectRemoveLocal(multiInstanceName, oldServerId, roleId));
		// 总是删除
		var removeResult = removeLocalAndTrigger(roleId);
		if (removeResult != 0)
			return removeResult;

		var arg = new LogoutEventArgument(this, roleId, logoutReason);
		var ret = logoutEvents.triggerEmbed(this, arg);
		if (ret != 0)
			return ret;
		logoutEvents.triggerProcedure(providerApp.zeze, this, arg);
		Transaction.whileCommit(() -> logoutEvents.triggerThread(providerApp.zeze, this, arg, roleId));
		// 仅最终登出清理 ReliableNotify 队列根行；重登补登出需保留队列供后续 reliableNotifySync 使用。
		if (logoutReason == LogoutReason.LOGOUT) {
			openQueue(roleId).remove();
			// 同步清零索引，避免后续 ReLogin 校验与已删队列不一致。
			var online = getOnline(roleId);
			if (online != null) {
				online.setReliableNotifyConfirmIndex(0);
				online.setReliableNotifyIndex(0);
			}
		}
		return 0;
	}

	private long linkBrokenTrigger(@SuppressWarnings("unused") String account, long roleId) throws Exception {
		var arg = new LinkBrokenArgument(roleId);
		// 由于account可能没有，这里就不传递这个参数了。
		var ret = linkBrokenEvents.triggerEmbed(this, arg);
		if (ret != 0)
			return ret;
		linkBrokenEvents.triggerProcedure(providerApp.zeze, this, arg);
		Transaction.whileCommit(() -> linkBrokenEvents.triggerThread(providerApp.zeze, this, arg, roleId));
		return 0;
	}

	private long loginTrigger(String account, long roleId) throws Exception {
		// 挂 whileCommit 计数，避免事务 redo 重复累加。
		Transaction.whileCommit(loginTimes::incrementAndGet);
		var arg = new LoginArgument(this, account, roleId);
		var ret = loginEvents.triggerEmbed(this, arg);
		if (ret != 0)
			return ret;
		loginEvents.triggerProcedure(providerApp.zeze, this, arg);
		Transaction.whileCommit(() -> loginEvents.triggerThread(providerApp.zeze, this, arg, roleId));
		return 0;
	}

	private long reloginTrigger(String account, long roleId) throws Exception {
		// 同 loginTrigger，挂 whileCommit 防 redo 重复计数。
		Transaction.whileCommit(loginTimes::incrementAndGet);
		var arg = new LoginArgument(this, account, roleId);
		var ret = reloginEvents.triggerEmbed(this, arg);
		if (ret != 0)
			return ret;
		reloginEvents.triggerProcedure(providerApp.zeze, this, arg);
		Transaction.whileCommit(() -> reloginEvents.triggerThread(providerApp.zeze, this, arg, roleId));
		return 0;
	}

	private long tryLogout(BDelayLogoutCustom custom) throws Exception {
		var roleId = custom.getRoleId();
		var currentLoginVersion = custom.getLoginVersion();
		// local online 独立判断version分别尝试删除。
		var local = _tlocal.get(roleId);
		if (local != null && local.getLoginVersion() == currentLoginVersion) {
			var ret = removeLocalAndTrigger(roleId);
			logger.info("tryLogout: roleId={}, currentLoginVersion={}, removeLocalAndTrigger={}",
					roleId, currentLoginVersion, ret);
			if (ret != 0)
				return ret;
		}
		// 如果玩家在延迟期间建立了新的登录，下面版本号判断会失败。
		var onlineShared = getOnlineShared(roleId);
		var logoutVersion = onlineShared != null ? onlineShared.getLogoutVersion() : -1;
		if (onlineShared != null && onlineShared.getLink().getState() != eOffline
				&& onlineShared.getLoginVersion() == currentLoginVersion
				&& assignLogoutVersion(onlineShared)) {
			var ret = logoutTrigger(roleId, LogoutReason.LOGOUT);
			logger.info("tryLogout: roleId={}, state={}, currentLoginVersion={}, logoutVersion={}, logoutTrigger={}",
					roleId, onlineShared.getLink().getState(), currentLoginVersion, logoutVersion, ret);
			if (ret != 0)
				return ret;
		} else {
			logger.info("tryLogout: roleId={}, state={}, version.login/logoutVersion={}/{}, currentLoginVersion={}",
					roleId, onlineShared != null ? onlineShared.getLink().getState() : -1,
					onlineShared != null ? onlineShared.getLoginVersion() : -1, logoutVersion, currentLoginVersion);
		}
		return Procedure.Success;
	}

	/**
	 * 通过 projectName 查找当前 JVM 内的默认 Online 实例。
	 * 用于 Timer 持久化数据（如 BDelayLogoutCustom）在进程重启后恢复 Online 上下文，
	 * 替代 static Online defaultInstance 的方式。
	 */
	public static @Nullable Online findOnline(String projectName) {
		var app = Application.getAppInstance(projectName);
		if (app == null) {
			logger.warn("findOnline: Application not found. projectName={}", projectName);
			return null;
		}
		var pApp = app.getProviderApp();
		if (pApp == null)
			return null;
		if (!(pApp.providerImplement instanceof ProviderWithOnline pwo)) {
			logger.warn("findOnline: providerImplement is not ProviderWithOnline. projectName={}", projectName);
			return null;
		}
		return pwo.getOnline();
	}

	public static class DelayLogout implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) throws Exception {
			assert context.customData != null;
			logout((BDelayLogoutCustom)context.customData);
		}

		public static void logout(BDelayLogoutCustom custom) throws Exception {
			var defaultOnline = Online.findOnline(custom.getProjectName());
			if (defaultOnline == null)
				return; // 应用未启动或已停止：忽略
			// defaultOnline 负责根据 OnlineSetName 路由到具体的 OnlineSet
			var onlineSet = defaultOnline.getOnline(custom.getOnlineSetName());
			if (onlineSet == null) {
				logger.log(Level.ERROR, "DelayLogout({}): roleId={}, loginVersion={}, not found OnlineSetName",
						custom.getOnlineSetName(), custom.getRoleId(), custom.getLoginVersion());
				return;
			}
			var ret = onlineSet.tryLogout(custom);
			logger.log(ret == 0 ? Level.INFO : Level.ERROR,
					"DelayLogout({}): roleId={}, loginVersion={}, tryLogout={}",
					custom.getOnlineSetName(), custom.getRoleId(), custom.getLoginVersion(), ret);
			if (ret != 0)
				// 抛出异常使 Timer 嵌套过程连同半程写入整体回滚，残留状态由 verifyLocal 收敛。
				throw new RuntimeException("DelayLogout tryLogout fail, rollback half-written state. ret=" + ret
						+ ", roleId=" + custom.getRoleId() + ", loginVersion=" + custom.getLoginVersion());
		}
	}

	public long onSendError(String account, long roleId,
							String linkName, long linkSid) {
		// 仅将当前 link 的 eLogined 状态幂等标记为 eLinkBroken（不建行、不触发登出）；
		// 登出由 linkBroken 调度的 DelayLogout 与 verifyLocal 收敛。
		var onlineShared = getOnlineShared(roleId);
		if (onlineShared == null)
			return 0;
		var link = onlineShared.getLink();
		if (link.getState() != eLogined)
			return 0;
		// 仅处理当前 link 的报告，忽略旧连接迟到事件。
		if (!link.getLinkName().equals(linkName) || link.getLinkSid() != linkSid) {
			logger.info("sendError({}): account={}, roleId={}, linkName={}, linkSid={} != linkName={}, linkSid={}",
					multiInstanceName, account, roleId, linkName, linkSid, link.getLinkName(), link.getLinkSid());
			return 0;
		}
		onlineShared.setLink(new BLink(link.getLinkName(), link.getLinkSid(), eLinkBroken));
		logger.info("sendError({}): account={}, roleId={}, linkName={}, linkSid={}, mark eLinkBroken"
						+ " (logout converges via DelayLogout/verifyLocal)",
				multiInstanceName, account, roleId, linkName, linkSid);
		return 0;
	}

	public long linkBroken(String account, long roleId,
						   String linkName, long linkSid) throws Exception {
		// 不自动建行，忽略已登出或未知条目。
		var onlineShared = getOnlineShared(roleId);
		if (onlineShared == null || onlineShared.getLink().getState() == eOffline)
			return 0;

		var local = _tlocal.get(roleId);
		if (local == null) {
			// 崩溃重启后 _tlocal 丢失但仍归属本机且 link 匹配时，仍需推进 eLinkBroken 并调度延迟登出。
			var link = onlineShared.getLink();
			if (!link.getLinkName().equals(linkName) || link.getLinkSid() != linkSid) {
				logger.info("linkBroken({}): account={}, roleId={}, linkName={}, linkSid={} != linkName={}, linkSid={}",
						multiInstanceName, account, roleId, linkName, linkSid, link.getLinkName(), link.getLinkSid());
				return 0;
			}
			logger.info("linkBroken({}): account={}, roleId={}, linkName={}, linkSid={}, roleId not found in tlocal",
					multiInstanceName, account, roleId, linkName, linkSid);
			var bOnline = getOnline(roleId);
			if (bOnline == null || bOnline.getServerId() != providerApp.zeze.getConfig().getServerId())
				return 0; // 不在本机登录。
			onlineShared.setLink(new BLink(link.getLinkName(), link.getLinkSid(), eLinkBroken));
			var zezeGhost = providerApp.zeze;
			zezeGhost.getTimer().schedule(TimerSpec.ofDelay(zezeGhost.getConfig().getOnlineLogoutDelay()).times(1),
					DelayLogout.class, new BDelayLogoutCustom(roleId, onlineShared.getLoginVersion(),
							multiInstanceName, zezeGhost.getProjectName()));
			return 0;
		}

		// 本机数据已经过时，马上删除。
		if (local.getLoginVersion() != onlineShared.getLoginVersion()) {
			var ret = removeLocalAndTrigger(roleId);
			if (ret != 0) {
				logger.info("linkBroken({}): account={}, roleId={}, linkName={}, linkSid={}, removeLocalAndTrigger={}",
						multiInstanceName, account, roleId, linkName, linkSid, ret);
				return ret;
			}
		}

		// skip not owner: 仅仅检查LinkSid是不充分的。后面继续检查LoginVersion。
		var link = onlineShared.getLink();
		if (!link.getLinkName().equals(linkName) || link.getLinkSid() != linkSid) {
			logger.info("linkBroken({}): account={}, roleId={}, linkName={}, linkSid={} != linkName={}, linkSid={}",
					multiInstanceName, account, roleId, linkName, linkSid, link.getLinkName(), link.getLinkSid());
			return 0;
		}

		onlineShared.setLink(new BLink(link.getLinkName(), link.getLinkSid(), eLinkBroken));
		// local 在这个流程里面不需要setLink，如果是这个登录的，那么扇面已经删除（removeLocalAndTrigger），否则不需要修改。

		var ret = linkBrokenTrigger(account, roleId);
		// for shorter use
		var zeze = providerApp.zeze;
		var delay = zeze.getConfig().getOnlineLogoutDelay();
		logger.info("linkBroken({}): account={}, roleId={}, linkName={}, linkSid={}, triggerEmbed={}, delay={}",
				multiInstanceName, account, roleId, linkName, linkSid, ret, delay);
		if (ret != 0)
			return ret;
		zeze.getTimer().schedule(TimerSpec.ofDelay(delay).times(1), DelayLogout.class, new BDelayLogoutCustom(roleId, onlineShared.getLoginVersion(),
				multiInstanceName, zeze.getProjectName()));
		return 0;
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).withContext().send(p)} 替代。 */
	@Deprecated
	public void send(long roleId, Protocol<?> p) {
		OnlineSpec.ofRole(this, roleId).withContext().send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).send(p)} 替代。 */
	@Deprecated
	public void sendOnline(long roleId, Protocol<?> p) {
		OnlineSpec.ofRole(this, roleId).send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).withContext().sendRpc(rpc, responseHandle)} 替代。 */
	@Deprecated
	public <A extends Serializable, R extends Serializable> void sendRpc(
			long roleId, Rpc<A, R> rpc, ProtocolHandle<Rpc<A, R>> responseHandle) {
		OnlineSpec.ofRole(this, roleId).withContext().sendRpc(rpc, responseHandle);
	}

	/**
	 * @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).withContext().timeout(timeoutMs)
	 * 		.sendRpc(rpc, responseHandle)} 替代。
	 */
	@Deprecated
	public <A extends Serializable, R extends Serializable> void sendRpc(
			long roleId, Rpc<A, R> rpc, ProtocolHandle<Rpc<A, R>> responseHandle, int timeoutMs) {
		OnlineSpec.ofRole(this, roleId).withContext().timeout(timeoutMs).sendRpc(rpc, responseHandle);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).sendRpc(rpc, responseHandle)} 替代。 */
	@Deprecated
	public <A extends Serializable, R extends Serializable> void sendOnlineRpc(
			long roleId, Rpc<A, R> rpc, ProtocolHandle<Rpc<A, R>> responseHandle) {
		OnlineSpec.ofRole(this, roleId).sendRpc(rpc, responseHandle);
	}

	// 在指定Online上发送
	public <A extends Serializable, R extends Serializable> boolean sendOnlineRpc(
			long roleId, Rpc<A, R> rpc, @Nullable ProtocolHandle<Rpc<A, R>> responseHandle, int timeoutMs, boolean quietWhenAbsent) {
		var service = providerApp.providerService;
		// try remove. 只维护一个上下文。多次发送相同rpc会移除旧上下文。see Rpc.Send
		service.removeRpcContext(rpc.getSessionId(), rpc);
		rpc.setResponseHandle(responseHandle);
		var sessionId = service.addRpcContext(rpc);
		rpc.setSessionId(sessionId);
		rpc.setTimeout(timeoutMs);
		rpc.setIsTimeout(false);
		rpc.setRequest(true);
		rpc.schedule(service, sessionId, timeoutMs);
		boolean sent;
		try {
			sent = sendDirect(roleId, rpc, quietWhenAbsent);
		} catch (Throwable t) {
			if (service.removeRpcContext(sessionId, rpc) && rpc.getFuture() != null)
				rpc.getFuture().setException(t);
			throw t;
		}
		if (!sent) {
			if (!service.removeRpcContext(sessionId, rpc))
				return true; // 已被并发应答或断连路径消费
			if (rpc.getFuture() != null)
				rpc.getFuture().setException(new IllegalStateException("sendRpc fail."));
		}
		return sent;
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).sendRpcForWait(rpc)} 替代。 */
	@Deprecated
	public <A extends Serializable, R extends Serializable> TaskCompletionSource<R> sendOnlineRpcForWait(
			long roleId, Rpc<A, R> rpc) {
		return OnlineSpec.ofRole(this, roleId).sendRpcForWait(rpc);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).timeout(timeoutMs).sendRpcForWait(rpc)} 替代。 */
	@Deprecated
	public <A extends Serializable, R extends Serializable> TaskCompletionSource<R> sendOnlineRpcForWait(
			long roleId, Rpc<A, R> rpc, int timeoutMs) {
		return OnlineSpec.ofRole(this, roleId).timeout(timeoutMs).sendRpcForWait(rpc);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofAllOnline(online, roleId).send(p)} 替代。 */
	@Deprecated
	public void sendAllOnlines(long roleId, Protocol<?> p) {
		OnlineSpec.ofAllOnline(this, roleId).send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRoles(online, roleIds).withContext().send(p)} 替代。 */
	@Deprecated
	public void send(Collection<Long> roleIds, Protocol<?> p) {
		OnlineSpec.ofRoles(this, roleIds).withContext().send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRoles(online, roleIds).send(p)} 替代。 */
	@Deprecated
	public void sendOnline(Collection<Long> roleIds, Protocol<?> p) {
		OnlineSpec.ofRoles(this, roleIds).send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofAllOnline(online, roleIds).send(p)} 替代。 */
	@Deprecated
	public void sendAllOnlines(Collection<Long> roleIds, Protocol<?> p) {
		OnlineSpec.ofAllOnline(this, roleIds).send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).withContext().send(p)} 替代，事务内自动在提交时发送。 */
	@Deprecated
	public void sendWhileCommit(long roleId, Protocol<?> p) {
		OnlineSpec.ofRole(this, roleId).withContext().send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).send(p)} 替代，事务内自动在提交时发送。 */
	@Deprecated
	public void sendWhileCommitOnline(long roleId, Protocol<?> p) {
		OnlineSpec.ofRole(this, roleId).send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofAllOnline(online, roleId).send(p)} 替代，事务内自动在提交时发送。 */
	@Deprecated
	public void sendWhileCommitAllOnlines(long roleId, Protocol<?> p) {
		OnlineSpec.ofAllOnline(this, roleId).send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRoles(online, roleIds).withContext().send(p)} 替代，事务内自动在提交时发送。 */
	@Deprecated
	public void sendWhileCommit(Collection<Long> roleIds, Protocol<?> p) {
		OnlineSpec.ofRoles(this, roleIds).withContext().send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRoles(online, roleIds).send(p)} 替代，事务内自动在提交时发送。 */
	@Deprecated
	public void sendWhileCommitOnline(Collection<Long> roleIds, Protocol<?> p) {
		OnlineSpec.ofRoles(this, roleIds).send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofAllOnline(online, roleIds).send(p)} 替代，事务内自动在提交时发送。 */
	@Deprecated
	public void sendWhileCommitAllOnlines(Collection<Long> roleIds, Protocol<?> p) {
		OnlineSpec.ofAllOnline(this, roleIds).send(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).withContext().sendWhileRollback(p)} 替代。 */
	@Deprecated
	public void sendWhileRollback(long roleId, Protocol<?> p) {
		OnlineSpec.ofRole(this, roleId).withContext().sendWhileRollback(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRole(online, roleId).sendWhileRollback(p)} 替代。 */
	@Deprecated
	public void sendWhileRollbackOnline(long roleId, Protocol<?> p) {
		OnlineSpec.ofRole(this, roleId).sendWhileRollback(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofAllOnline(online, roleId).sendWhileRollback(p)} 替代。 */
	@Deprecated
	public void sendWhileRollbackAllOnlines(long roleId, Protocol<?> p) {
		OnlineSpec.ofAllOnline(this, roleId).sendWhileRollback(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRoles(online, roleIds).withContext().sendWhileRollback(p)} 替代。 */
	@Deprecated
	public void sendWhileRollback(Collection<Long> roleIds, Protocol<?> p) {
		OnlineSpec.ofRoles(this, roleIds).withContext().sendWhileRollback(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRoles(online, roleIds).sendWhileRollback(p)} 替代。 */
	@Deprecated
	public void sendWhileRollbackOnline(Collection<Long> roleIds, Protocol<?> p) {
		OnlineSpec.ofRoles(this, roleIds).sendWhileRollback(p);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofAllOnline(online, roleIds).sendWhileRollback(p)} 替代。 */
	@Deprecated
	public void sendWhileRollbackAllOnlines(Collection<Long> roleIds, Protocol<?> p) {
		OnlineSpec.ofAllOnline(this, roleIds).sendWhileRollback(p);
	}

	/**
	 * @deprecated 使用 {@code OnlineSpec.ofRoles(online, roleIds).withContext().quietWhenAbsent(quietWhenAbsent)
	 * 		.sendNow(typeId, fullEncodedProtocol)} 替代（立即语义与发送计数保持一致）。
	 */
	@Deprecated
	public int send(Collection<Long> roleIds, long typeId, Binary fullEncodedProtocol,
					boolean quietWhenAbsent) {
		return OnlineSpec.ofRoles(this, roleIds).withContext().quietWhenAbsent(quietWhenAbsent).sendNow(typeId, fullEncodedProtocol);
	}

	/**
	 * @deprecated 使用 {@code OnlineSpec.ofRoles(online, roleIds).quietWhenAbsent(quietWhenAbsent)
	 * 		.sendNow(typeId, fullEncodedProtocol)} 替代（立即语义与发送计数保持一致）。
	 */
	@Deprecated
	public int sendOnline(Collection<Long> roleIds, long typeId, Binary fullEncodedProtocol,
						  boolean quietWhenAbsent) {
		return OnlineSpec.ofRoles(this, roleIds).quietWhenAbsent(quietWhenAbsent).sendNow(typeId, fullEncodedProtocol);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRoles(online, roleIds).withContext().sendNow(typeId, fullEncodedProtocol)} 替代（立即语义与发送计数保持一致）。 */
	@Deprecated
	public int send(Collection<Long> roleIds, long typeId, Binary fullEncodedProtocol) {
		return OnlineSpec.ofRoles(this, roleIds).withContext().sendNow(typeId, fullEncodedProtocol);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofRoles(online, roleIds).sendNow(typeId, fullEncodedProtocol)} 替代（立即语义与发送计数保持一致）。 */
	@Deprecated
	public int sendOnline(Collection<Long> roleIds, long typeId, Binary fullEncodedProtocol) {
		return OnlineSpec.ofRoles(this, roleIds).sendNow(typeId, fullEncodedProtocol);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofAllOnline(online, roleIds).send(typeId, fullEncodedProtocol)} 替代。 */
	@Deprecated
	public void sendAllOnlines(Collection<Long> roleIds, long typeId, Binary fullEncodedProtocol) {
		OnlineSpec.ofAllOnline(this, roleIds).send(typeId, fullEncodedProtocol);
	}

	private long triggerLinkBroken(String linkName, LongList errorSids,
								   Map<Long, Long> context) {
		errorSids.foreach(linkSid -> {
			var roleId = context.get(linkSid);
			// 补发的linkBroken没有account上下文。
			var rc = roleId != null
					? providerApp.zeze.newProcedure(() -> onSendError("", roleId, linkName, linkSid),
					"Online.triggerLinkBroken").call()
					: 0;
			if (rc != 0)
				logger.error("triggerLinkBroken failed: linkName={}, linkSid={}, roleId={}, rc={}",
						linkName, linkSid, roleId, rc);
		});
		return 0;
	}

	/**
	 * 直接通过Link链接发送Send协议。
	 */
	public boolean send(AsyncSocket link, Map<Long, Long> contexts, Send send) {
		var connector = link.getConnector();
		if (connector == null)
			throw new IllegalStateException("link socket has no connector");
		return 0 == ProviderService.sendCallbackBrokenTimeout(connector, send,
			rpc -> triggerLinkBroken(
				ProviderService.getLinkName(link),
				send.isTimeout() ? send.Argument.getLinkSids() : send.Result.getErrorLinkSids(),
				contexts));
	}

	// 直接通过 linkName, linkSid 发送协议。
	public boolean send(String linkName, long linkSid, Protocol<?> p) {
		return send(null, linkName, linkSid, p);
	}

	public boolean send(@Nullable Long roleId, String linkName, long linkSid, Protocol<?> p) {
		if (p instanceof Rpc && p.isRequest())
			throw new IllegalArgumentException(p.getClass().getName() + " is rpc. please use sendRpc/sendOnlineRpc");
		var connector = providerApp.providerService.getLinks().get(linkName);
		if (connector == null) {
			logger.warn("send({}): link connector not found. name={}", p.getTypeId(), linkName);
			return false;
		}
		var link = connector.getSocket();
		if (link == null) {
			logger.warn("send({}): link socket not found. name={}", p.getTypeId(), linkName);
			return false;
		}
		if (AsyncSocket.ENABLE_PROTOCOL_LOG && AsyncSocket.canLogProtocol(p.getTypeId()))
			AsyncSocket.log("Send", roleId != null ? roleId : 0, p);
		var send = new Send(new BSend(p));
		send.Argument.getLinkSids().add(linkSid);
		var sent = send(link, roleId != null ? Map.of(linkSid, roleId) : Map.of(), send);
		if (sent)
			ProviderService.recordSendSize(send.Argument);
		return sent;
	}

	public static final class LinkRoles {
		final String linkName;
		final @Nullable AsyncSocket linkSocket;
		final Send send;
		final LongList roleIds = new LongList();

		public LinkRoles(String linkName, @Nullable AsyncSocket linkSocket,
						 long typeId, Binary fullEncodedProtocol) {
			this.linkName = linkName;
			this.linkSocket = linkSocket;
			send = new Send(new BSend(typeId, fullEncodedProtocol));
		}

		LinkRoles(String linkName, @Nullable AsyncSocket linkSocket) {
			this.linkName = linkName;
			this.linkSocket = linkSocket;
			send = new Send(new BSend());
		}
	}

	private static @Nullable AsyncSocket getLinkSocket(ConcurrentHashMap<String, Connector> links,
													   String linkName, long roleId) {
		var connector = links.get(linkName);
		if (connector == null) {
			logger.warn("getLinkSocket: not found connector for linkName={} roleId={}", linkName, roleId);
			return null;
		}
		if (!connector.isHandshakeDone()) {
			logger.warn("getLinkSocket: not isHandshakeDone for linkName={} roleId={}", linkName, roleId);
			return null;
		}
		var linkSocket = connector.getSocket();
		if (linkSocket == null) {
			logger.warn("getLinkSocket: closed connector for linkName={} roleId={}", linkName, roleId);
			return null;
		}
		return linkSocket;
	}

	private void processErrorSids(LongList errorSids, LinkRoles group) {
		errorSids.foreach(linkSid -> TaskSpec.ofProcedure(providerApp.zeze.newProcedure(() -> {
			int idx = group.send.Argument.getLinkSids().indexOf(linkSid);
			// 补发的linkBroken没有account上下文
			return idx >= 0 ? onSendError("", group.roleIds.get(idx), group.linkName, linkSid) : 0;
		}, "Online.triggerLinkBroken2")).run());
	}

	private static long getTypeId(Binary fullEncodedProtocol) {
		int moduleId = ByteBuffer.ToInt(fullEncodedProtocol.bytesUnsafe(), fullEncodedProtocol.getOffset());
		int protocolId = ByteBuffer.ToInt(fullEncodedProtocol.bytesUnsafe(), fullEncodedProtocol.getOffset() + 4);
		return Protocol.makeTypeId(moduleId, protocolId);
	}

	private static long logTypeId(long typeId, @Nullable Binary fullEncodedProtocol) {
		return fullEncodedProtocol != null && fullEncodedProtocol.size() >= 8 ? getTypeId(fullEncodedProtocol) : typeId;
	}

	private int flushGroups(HashMap<String, LinkRoles> groups, @Nullable Protocol<?> protocol) {
		Binary sharedBinary = null;
		if (protocol != null && groups.size() > 1) {
			int liveLinks = 0;
			for (var group : groups.values()) {
				if (group.linkSocket != null && ++liveLinks > 1) {
					sharedBinary = new Binary(protocol.encode());
					break;
				}
			}
		}

		int sendCount = 0;
		for (var group : groups.values()) {
			if (group.linkSocket == null) {
				processErrorSids(group.send.Argument.getLinkSids(), group);
				continue; // link miss process done
			}
			if (protocol != null) {
				if (sharedBinary != null) {
					group.send.Argument.setProtocolType(protocol.getTypeId());
					group.send.Argument.setProtocolWholeData(sharedBinary);
				} else {
					group.send.Argument.setDirectProtocol(protocol);
				}
			}

			group.roleIds.foreach(this::setLocalActiveTimeIfPresent);
			var connector = group.linkSocket.getConnector();
			if (connector == null)
				throw new IllegalStateException("link socket has no connector");
			if (0 == ProviderService.sendCallbackBrokenTimeout(
				connector,
				group.send,
				rpc -> {
				var send = group.send;
				var errorSids = send.isTimeout() ? send.Argument.getLinkSids() : send.Result.getErrorLinkSids();
				processErrorSids(errorSids, group);
				return Procedure.Success;
			})) {
				sendCount++;
				ProviderService.recordSendSize(group.send.Argument);
			}
		}
		return sendCount;
	}

	// 可在事务外执行
	public int sendDirect(Iterable<Long> roleIds, long typeId, Binary fullEncodedProtocol,
						  boolean quietWhenAbsent) {
		return sendDirect0(roleIds, typeId, fullEncodedProtocol, null, quietWhenAbsent);
	}

	// 可在事务外执行：按实际活跃 Link 数动态分流（0 跳过编码、1 原地嵌套编码、>=2 预编码复用）
	public int sendDirect(Iterable<Long> roleIds, Protocol<?> p, boolean quietWhenAbsent) {
		return sendDirect0(roleIds, p.getTypeId(), null, p, quietWhenAbsent);
	}

	private int sendDirect0(Iterable<Long> roleIds, long typeId,
							@Nullable Binary fullEncodedProtocol, @Nullable Protocol<?> protocol,
							boolean quietWhenAbsent) {
		var roleIdSet = new LongHashSet();
		for (var roleId : roleIds)
			roleIdSet.add(roleId); // 去重
		if (roleIdSet.isEmpty())
			return 0;
		var groups = new HashMap<String, LinkRoles>();
		var links = providerApp.providerService.getLinks();
		for (var it = roleIdSet.iterator(); it.moveToNext(); ) {
			var roleId = it.value();
			var onlineShared = _tOnlineShared.selectDirty(roleId);
			if (onlineShared == null) {
				if (!quietWhenAbsent) {
					logger.info("sendDirects({}): not found roleId={} in _tonline",
							logTypeId(typeId, fullEncodedProtocol), roleId);
				}
				continue;
			}
			var link = onlineShared.getLink();
			var state = link.getState();
			if (state != eLogined) {
				if (!quietWhenAbsent) {
					logger.debug("sendDirects({}): state={} != eLogined for roleId={}",
							logTypeId(typeId, fullEncodedProtocol), state, roleId);
				}
				continue;
			}
			var linkName = link.getLinkName();
			// 后面保存connector.socket并使用，如果之后连接被关闭，以后发送协议失败。
			var group = groups.get(linkName);
			if (group == null) {
				var linkSocket = getLinkSocket(links, linkName, roleId); // maybe null
				group = fullEncodedProtocol != null
						? new LinkRoles(linkName, linkSocket, typeId, fullEncodedProtocol)
						: new LinkRoles(linkName, linkSocket);
				groups.put(linkName, group);
			}
			group.send.Argument.getLinkSids().add(link.getLinkSid());
			group.roleIds.add(roleId);
		}
		return flushGroups(groups, protocol);
	}

	// 可在事务外执行
	public boolean sendDirect(long roleId, long typeId, Binary fullEncodedProtocol, boolean quietWhenAbsent) {
		return sendDirect0(roleId, typeId, fullEncodedProtocol, null, quietWhenAbsent);
	}

	// 可在事务外执行：单角色单 Link 直接嵌套编码
	public boolean sendDirect(long roleId, Protocol<?> p, boolean quietWhenAbsent) {
		return sendDirect0(roleId, p.getTypeId(), null, p, quietWhenAbsent);
	}

	private boolean sendDirect0(long roleId, long typeId,
								@Nullable Binary fullEncodedProtocol, @Nullable Protocol<?> protocol,
								boolean quietWhenAbsent) {
		var onlineShared = _tOnlineShared.selectDirty(roleId);
		if (onlineShared == null) {
			if (!quietWhenAbsent) {
				logger.info("sendDirect({}): not found roleId={} in _tonline",
						logTypeId(typeId, fullEncodedProtocol), roleId);
			}
			return false;
		}
		var link = onlineShared.getLink();
		var state = link.getState();
		if (state != eLogined) {
			if (!quietWhenAbsent) {
				logger.debug("sendDirect({}): state={} != eLogined for roleId={}",
						logTypeId(typeId, fullEncodedProtocol), state, roleId);
			}
			return false;
		}
		var linkName = link.getLinkName();
		var connector = providerApp.providerService.getLinks().get(linkName);
		if (connector == null) {
			logger.warn("sendDirect({}): not found connector for linkName={} roleId={}",
					logTypeId(typeId, fullEncodedProtocol), linkName, roleId);
			// link miss
			TaskSpec.ofProcedure(providerApp.zeze.newProcedure(() -> {
				var rc = onSendError("", roleId, linkName, link.getLinkSid());
				if (rc != 0)
					logger.error("triggerLinkBroken0_a failed: linkName={}, linkSid={}, roleId={}, rc={}",
							linkName, link.getLinkSid(), roleId, rc);
				return rc;
			}, "Online.triggerLinkBroken0_a")).run();
			return false;
		}
		if (!connector.isHandshakeDone()) {
			logger.warn("sendDirect({}): not isHandshakeDone for linkName={} roleId={}",
					logTypeId(typeId, fullEncodedProtocol), linkName, roleId);
			// link miss
			TaskSpec.ofProcedure(providerApp.zeze.newProcedure(() -> {
				var rc = onSendError("", roleId, linkName, link.getLinkSid());
				if (rc != 0)
					logger.error("triggerLinkBroken0_b failed: linkName={}, linkSid={}, roleId={}, rc={}",
							linkName, link.getLinkSid(), roleId, rc);
				return rc;
			}, "Online.triggerLinkBroken0_b")).run();
			return false;
		}
		// 后面保存connector.socket并使用，如果之后连接被关闭，以后发送协议失败。
		var linkSocket = connector.getSocket();
		if (linkSocket == null) {
			logger.warn("sendDirect({}): closed connector for linkName={} roleId={}",
					logTypeId(typeId, fullEncodedProtocol), linkName, roleId);
			// link miss
			TaskSpec.ofProcedure(providerApp.zeze.newProcedure(() -> {
				var rc = onSendError("", roleId, linkName, link.getLinkSid());
				if (rc != 0)
					logger.error("triggerLinkBroken0_c failed: linkName={}, linkSid={}, roleId={}, rc={}",
							linkName, link.getLinkSid(), roleId, rc);
				return rc;
			}, "Online.triggerLinkBroken0_c")).run();
			return false;
		}
		Send send;
		if (protocol != null)
			send = new Send(new BSend(protocol));
		else if (fullEncodedProtocol != null)
			send = new Send(new BSend(typeId, fullEncodedProtocol));
		else
			throw new IllegalArgumentException("either protocol or fullEncodedProtocol must be non-null");
		send.Argument.getLinkSids().add(link.getLinkSid());
		setLocalActiveTimeIfPresent(roleId);
		boolean sent = 0 == ProviderService.sendCallbackBrokenTimeout(
			connector,
			send,
			rpc -> {
			if (send.isTimeout() || !send.Result.getErrorLinkSids().isEmpty()) {
				var linkSid = send.Argument.getLinkSids().get(0);
				// 补发的linkBroken没有account上下文
				var rc = providerApp.zeze.newProcedure(() -> onSendError("", roleId, linkName, linkSid),
						"Online.triggerLinkBroken1").call();
				if (rc != 0)
					logger.error("triggerLinkBroken1 failed: linkName={}, linkSid={}, roleId={}, rc={}",
							linkName, linkSid, roleId, rc);
			}
			return Procedure.Success;
		});
		if (sent)
			ProviderService.recordSendSize(send.Argument);
		return sent;
	}

	public void addReliableNotifyMark(long roleId, String listenerName) {
		var online = getLoginOnline(roleId);
		if (online == null)
			throw new IllegalStateException("Not Online. AddReliableNotifyMark: " + listenerName);
		online.getReliableNotifyMark().add(listenerName);
	}

	public void removeReliableNotifyMark(long roleId, String listenerName) {
		// 移除尽量通过，不做任何判断。
		var online = getOnline(roleId);
		if (online != null)
			online.getReliableNotifyMark().remove(listenerName);
	}

	/**
	 * 发送在线可靠协议，如果不在线等，仍然不会发送哦。
	 * 如果在事务中，则事务提交时才排队发送。如果不在事务中，马上排队发送。
	 *
	 * @param p 协议。
	 * @deprecated 使用 {@code OnlineSpec.ofReliableNotify(online, roleId, listenerName).send(p)} 替代。
	 */
	@Deprecated
	public void sendReliableNotify(long roleId, String listenerName, Protocol<?> p) {
		OnlineSpec.ofReliableNotify(this, roleId, listenerName).send(p);
	}

	private Zeze.Collections.Queue<BNotify> openQueue(long roleId) {
		return providerApp.zeze.getQueueModule().open(reliableNotifyQueueName(roleId), BNotify.class);
	}

	private String reliableNotifyQueueName(long roleId) {
		var prefix = "Zeze.Game.Online.ReliableNotifyQueue:";
		if (multiInstanceName.isEmpty())
			return prefix + roleId; // 默认集合保持旧键。
		var setName = Base64.getUrlEncoder().withoutPadding()
				.encodeToString(multiInstanceName.getBytes(StandardCharsets.UTF_8));
		return prefix + "Set:" + setName + ':' + roleId;
	}

	/**
	 * 在事务中迁移旧的非默认OnlineSet可靠通知索引。先停止旧写入者、结束旧会话并排空共享旧队列。
	 * 旧消息没有OnlineSet标识，不能自动拆分；队列非空时拒绝，默认集合旧键/索引保持原状。
	 */
	public void migrateLegacyReliableNotifyQueue(long roleId) {
		if (multiInstanceName.isEmpty())
			throw new IllegalStateException("default OnlineSet retains the legacy queue");
		var shared = getOnlineShared(roleId);
		if (shared != null && shared.getLink().getState() != eOffline)
			throw new IllegalStateException("end the OnlineSet session before migration");
		var oldQueue = providerApp.zeze.getQueueModule()
				.open("Zeze.Game.Online.ReliableNotifyQueue:" + roleId, BNotify.class);
		if (!oldQueue.isEmpty() || !openQueue(roleId).isEmpty())
			throw new IllegalStateException("drain reliable notifications before migration");
		var online = getOnline(roleId);
		if (online != null) {
			online.setReliableNotifyConfirmIndex(0);
			online.setReliableNotifyIndex(0);
		}
	}

	/**
	 * 发送在线可靠协议，如果不在线等，仍然不会发送。
	 * 如果在事务中，则事务提交时才排队发送。如果不在事务中，马上排队发送。
	 *
	 * @param fullEncodedProtocol 协议必须先编码，因为会跨事务。
	 * @deprecated 使用 {@code OnlineSpec.ofReliableNotify(online, roleId, listenerName).send(typeId, fullEncodedProtocol)} 替代。
	 */
	@Deprecated
	public void sendReliableNotify(long roleId,
								   String listenerName,
								   long typeId,
								   Binary fullEncodedProtocol) {
		OnlineSpec.ofReliableNotify(this, roleId, listenerName).send(typeId, fullEncodedProtocol);
	}

	public void sendReliableNotifyDirect(long roleId, String listenerName, long typeId, Binary fullEncodedProtocol, boolean quietWhenAbsent) {
		TaskSpec.ofProcedure(providerApp.zeze.newProcedure(() -> {
			var online = getLoginOnline(roleId);
			if (online == null)
				return Procedure.Success;
			if (!online.getReliableNotifyMark().contains(listenerName))
				return Procedure.Success; // 相关数据装载的时候要同步设置这个。

			// 先保存在再发送，然后客户端还会确认。
			// see Game.Login.Module: CLogin CReLogin CReliableNotifyConfirm 的实现。
			var queue = openQueue(roleId);
			var bNotify = new BNotify();
			bNotify.setFullEncodedProtocol(fullEncodedProtocol);
			queue.add(bNotify);

			// 不直接发送协议，是因为客户端需要识别ReliableNotify并进行处理（计数）。
			var notify = new SReliableNotify(new BReliableNotify(online.getReliableNotifyIndex()));
			online.setReliableNotifyIndex(online.getReliableNotifyIndex() + 1); // after set notify.Argument
			notify.Argument.getNotifies().add(fullEncodedProtocol);

			Transaction.whileCommit(() -> {
				if (AsyncSocket.ENABLE_PROTOCOL_LOG && AsyncSocket.canLogProtocol(typeId))
					AsyncSocket.log("Send", roleId + ":" + listenerName, notify);
				sendDirect(roleId, notify, quietWhenAbsent);
			});
			return Procedure.Success;
		}, "Online.sendReliableNotify." + listenerName)).executeOneByOne(listenerName);
	}

	/**
	 * 转发查询请求给RoleId。
	 *
	 * @param sender     查询发起者，结果发送给他。
	 * @param actionName 查询处理的实现
	 * @param roleId     目标角色
	 * @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleId)
	 * 		.parameter(parameter).transmit()} 替代。
	 */
	@Deprecated
	public void transmit(long sender, String actionName, long roleId, @Nullable Serializable parameter) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleId).parameter(parameter).transmit();
	}

	/** @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleId).transmit()} 替代。 */
	@Deprecated
	public void transmit(long sender, String actionName, long roleId) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleId).transmit();
	}

	public void processTransmit(long sender, String actionName, Iterable<Long> roleIds,
								@Nullable Binary parameter) {
		var handle = transmitActions.get(actionName);
		if (handle != null) {
			for (var target : roleIds) {
				var rc = TaskSpec.ofProcedure(providerApp.zeze.newProcedure(() -> handle.call(sender, target, parameter),
						"Online.transmit: " + actionName)).call();
				if (rc != 0)
					logger.error("transmit failed: actionName={}, sender={}, target={}, rc={}",
							actionName, sender, target, rc);
			}
		} else {
			var sample = new ArrayList<Long>();
			var size = 0;
			for (var target : roleIds) {
				size++;
				if (sample.size() < 8)
					sample.add(target);
			}
			logger.error("transmit unknown action: actionName={}, sender={}, onlineSetName={}, roles.size={}, sample={}",
					actionName, sender, multiInstanceName, size, sample);
		}
	}

	public static final class RoleOnServer {
		int serverId = -1; // providerId
		final HashSet<Long> roles = new HashSet<>();

		@Override
		public String toString() {
			return roles.toString();
		}
	}

	public IntHashMap<RoleOnServer> groupByServerId(Iterable<Long> roleIds) {
		var groups = new IntHashMap<RoleOnServer>();
		var groupNotOnline = new RoleOnServer(); // LinkName is Empty And Socket is null.
		groups.put(-1, groupNotOnline);

		for (var roleId : roleIds) {
			var online = getLoginOnline(roleId);
			if (online == null) {
				groupNotOnline.roles.add(roleId);
				continue;
			}

			// 后面保存connector.Socket并使用，如果之后连接被关闭，以后发送协议失败。
			var group = groups.get(online.getServerId());
			if (group == null) {
				group = new RoleOnServer();
				group.serverId = online.getServerId();
				groups.put(group.serverId, group);
			}
			group.roles.add(roleId);
		}
		return groups;
	}

	private static RoleOnServer merge(@Nullable RoleOnServer current, RoleOnServer m) {
		if (current == null)
			return m;
		current.roles.addAll(m.roles);
		return current;
	}

	public void transmitEmbed(long sender, String actionName, Iterable<Long> roleIds,
							  @Nullable Binary parameter, boolean processNotOnline) {
		if (!providerApp.zeze.getConfig().hasGlobal()) {
			if (!processNotOnline) {
				var onlineRoles = new ArrayList<Long>();
				for (var roleId : roleIds) {
					if (isOnline(roleId))
						onlineRoles.add(roleId);
				}
				roleIds = onlineRoles;
			}
			processTransmit(sender, actionName, roleIds, parameter);
			return;
		}

		var groups = groupByServerId(roleIds);
		RoleOnServer groupLocal = null;
		for (var it = groups.iterator(); it.moveToNext(); ) {
			var group = it.value();
			if (group.serverId == -1) {
				// not online
				if (processNotOnline)
					groupLocal = merge(groupLocal, group);
				else
					logger.info("transmit not online roles={}", group);
				continue;
			}
			if (group.serverId == providerApp.zeze.getConfig().getServerId()) {
				// loopback 就是当前gs.
				groupLocal = merge(groupLocal, group);
				continue;
			}
			var transmit = new Transmit();
			transmit.Argument.setActionName(actionName);
			transmit.Argument.setSender(sender);
			transmit.Argument.getRoles().addAll(group.roles);
			transmit.Argument.setOnlineSetName(multiInstanceName);
			if (parameter != null)
				transmit.Argument.setParameter(parameter);
			var directService = providerApp.providerDirectService;
			if (directService == null)
				throw new IllegalStateException("ProviderApp is created without providerDirectService");
			var ps = directService.providerByServerId.get(group.serverId);
			if (ps == null) {
				logger.warn("transmitEmbed: provider direct route missing, degrade to local. serverId={}, action={}, roles={}",
						group.serverId, actionName, group.roles);
				if (groupLocal == null)
					groupLocal = new RoleOnServer();
				groupLocal.roles.addAll(group.roles);
				continue;
			}
			var socket = directService.GetSocket(ps.getSessionId());
			if (socket == null) {
				logger.warn("transmitEmbed: provider direct socket not ready, degrade to local. serverId={}, action={}, roles={}",
						group.serverId, actionName, group.roles);
				if (groupLocal == null)
					groupLocal = new RoleOnServer();
				groupLocal.roles.addAll(group.roles);
				continue;
			}
			Transaction.whileCommit(() -> transmit.Send(socket));
		}
		if (groupLocal != null && !groupLocal.roles.isEmpty())
			processTransmit(sender, actionName, groupLocal.roles, parameter);
	}

	/** @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleIds).transmit()} 替代。 */
	@Deprecated
	public void transmit(long sender, String actionName, Iterable<Long> roleIds) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleIds).transmit();
	}

	public void transmit(long sender, String actionName, Iterable<Long> roleIds,
						 @Nullable Serializable parameter, boolean processNotOnline) {
		transmitTask(sender, actionName, roleIds, parameter, processNotOnline).run();
	}

	TaskSpec<Long> transmitTask(long sender, String actionName, Iterable<Long> roleIds,
						 @Nullable Serializable parameter, boolean processNotOnline) {
		if (!transmitActions.containsKey(actionName))
			throw new UnsupportedOperationException("Unknown Action Name: " + actionName);
		ByteBuffer bb;
		if (parameter != null) {
			bb = ByteBuffer.encode(parameter);
		} else
			bb = null;
		// 发送协议请求在另外的事务中执行。
		return TaskSpec.ofProcedure(providerApp.zeze.newProcedure(() -> {
			transmitEmbed(sender, actionName, roleIds, bb != null ? new Binary(bb) : null, processNotOnline);
			return Procedure.Success;
		}, "Online.transmit"));
	}

	/** @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleId).transmit()} 替代，事务内自动在提交时执行。 */
	@Deprecated
	public void transmitWhileCommit(long sender, String actionName, long roleId) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleId).transmit();
	}

	/**
	 * @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleId)
	 * 		.parameter(parameter).transmit()} 替代，事务内自动在提交时执行。
	 */
	@Deprecated
	public void transmitWhileCommit(long sender, String actionName, long roleId,
									@Nullable Serializable parameter) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleId).parameter(parameter).transmit();
	}

	/** @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleIds).transmit()} 替代，事务内自动在提交时执行。 */
	@Deprecated
	public void transmitWhileCommit(long sender, String actionName, Iterable<Long> roleIds) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleIds).transmit();
	}

	/**
	 * @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleIds)
	 * 		.parameter(parameter).transmit()} 替代，事务内自动在提交时执行。
	 */
	@Deprecated
	public void transmitWhileCommit(long sender, String actionName, Iterable<Long> roleIds,
									@Nullable Serializable parameter) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleIds).parameter(parameter).transmit();
	}

	/** @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleId).transmitWhileRollback()} 替代。 */
	@Deprecated
	public void transmitWhileRollback(long sender, String actionName, long roleId) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleId).transmitWhileRollback();
	}

	/**
	 * @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleId)
	 * 		.parameter(parameter).transmitWhileRollback()} 替代。
	 */
	@Deprecated
	public void transmitWhileRollback(long sender, String actionName, long roleId,
									  @Nullable Serializable parameter) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleId).parameter(parameter).transmitWhileRollback();
	}

	/** @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleIds).transmitWhileRollback()} 替代。 */
	@Deprecated
	public void transmitWhileRollback(long sender, String actionName, Iterable<Long> roleIds) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleIds).transmitWhileRollback();
	}

	/**
	 * @deprecated 使用 {@code OnlineSpec.ofTransmit(online, sender, actionName, roleIds)
	 * 		.parameter(parameter).transmitWhileRollback()} 替代。
	 */
	@Deprecated
	public void transmitWhileRollback(long sender, String actionName, Iterable<Long> roleIds,
									  @Nullable Serializable parameter) {
		OnlineSpec.ofTransmit(this, sender, actionName, roleIds).parameter(parameter).transmitWhileRollback();
	}

	private int broadcast(long typeId, Binary fullEncodedProtocol, int time, boolean onlySameVersion) {
		ZezeCounter.instance.addSendSize(typeId, fullEncodedProtocol.size()); // 内层协议在包装点归因
		var broadcast = new Broadcast(new BBroadcast.Data(typeId, fullEncodedProtocol, time, onlySameVersion));
		var pdata = broadcast.encode();
		int sendCount = 0;
		for (var link : providerApp.providerService.getLinks().values()) {
			// 单次读取 socket 后判空，避免与 Connector.stop 并发导致 NPE。
			var so = link.getSocket();
			if (so != null && so.Send(pdata)) {
				ZezeCounter.instance.addSendSize(Broadcast.TypeId_, pdata.size()); // wrapper归因
				sendCount++;
			}
		}
//		if (future != null)
		return sendCount;
	}

	public int broadcast(Protocol<?> p) {
		return broadcast(p, 60 * 1000, false);
	}

	public int broadcast(Protocol<?> p, boolean onlySameVersion) {
		return broadcast(p, 60 * 1000, onlySameVersion);
	}

	public int broadcast(Protocol<?> p, int time) {
		return broadcast(p, time, false);
	}

	public int broadcast(Protocol<?> p, int time, boolean onlySameVersion) {
		if (p instanceof Rpc && p.isRequest())
			throw new IllegalArgumentException(p.getClass().getName() + " is rpc. please use sendRpc/sendOnlineRpc");
		var typeId = p.getTypeId();
		if (AsyncSocket.ENABLE_PROTOCOL_LOG && AsyncSocket.canLogProtocol(typeId))
			AsyncSocket.log("Broc", providerApp.providerService.getLinks().size(), p);
		return broadcast(typeId, new Binary(p.encode()), time, onlySameVersion);
	}

	class VerifyBatch {
		private final ArrayList<Long> roleIds = new ArrayList<>();
		private int walkCount;
		private int removeCount;

		int getRemainCount() {
			return walkCount - removeCount;
		}

		void add(long roleId) {
			walkCount++;
			var aTime = localActiveTimes.get(roleId);
			if (aTime != null && System.currentTimeMillis() - aTime > localActiveTimeout) {
				roleIds.add(roleId);
				removeCount++;
			}
		}

		void tryPerform() {
			if (roleIds.size() > 10)
				perform();
		}

		void perform() {
			if (!roleIds.isEmpty()) {
				try {
					// 传播 tryRemoveLocal 失败码使整批回滚，随后仍发 CheckLinkSession 探测驱动清理。
					var rc = providerApp.zeze.newProcedure(() -> {
						for (var roleId : roleIds) {
							var rc2 = tryRemoveLocal(roleId, true);
							if (rc2 != 0) {
								logger.error("tryRemoveLocal fail. onlineSet={}, roleId={}, rc={}",
										getOnlineSetName(), roleId, rc2);
								return rc2;
							}
						}
						return 0L;
					}, "Online.verifyLocal").call();
					if (rc != 0)
						logger.error("verifyLocal batch failed: onlineSet={}, rc={}, roleIds={}",
								getOnlineSetName(), rc, roleIds);
					sendDirect(roleIds, new CheckLinkSession(), true);
				} catch (Exception e) {
					logger.error("", e);
				}
				roleIds.clear();
			}
		}
	}

	private void verifyLocal() throws Exception {
		var batch = new VerifyBatch();
		// 锁外执行事务
		_tlocal.walk((k, v) -> {
			batch.add(k);
			batch.tryPerform();
			return true;
		});
		batch.perform();
		verifyLocalCount.set(batch.getRemainCount());
	}

	private long tryRemoveLocal(long roleId, boolean notVerifyCount) throws Exception {
		var local = _tlocal.get(roleId);
		if (local == null)
			return 0;

		var onlineShared = getOnlineShared(roleId);
		if (onlineShared == null || onlineShared.getLink().getState() == eOffline
				|| onlineShared.getLoginVersion() != local.getLoginVersion())
			return removeLocalAndTrigger(roleId, notVerifyCount);
		if (onlineShared.getLink().getState() == eLinkBroken) {
			// eLinkBroken 残留（如 DelayLogout 失败回滚后）在此重走 tryLogout 收敛。
			return tryLogout(new BDelayLogoutCustom(roleId, onlineShared.getLoginVersion(),
					multiInstanceName, providerApp.zeze.getProjectName()));
		}
		return 0;
	}

	@RedirectToServer
	@TransactionLevelAnnotation(Level = TransactionLevel.None)
	protected void redirectRemoveLocal(int serverId, long roleId, @Nullable String instanceName) {
		var defaultOnline = getProviderWithOnline().getOnline();
		if (defaultOnline != null) {
			// 能收到redirect的肯定是defaultOnline，这里为了保险期间和代码更清楚，直接使用defaultOnline。
			var onlineSet = defaultOnline.getOnline(instanceName);
			if (onlineSet != null) {
				var rc = providerApp.zeze.newProcedure(() -> onlineSet.tryRemoveLocal(roleId, false),
						"Online.redirectRemoveLocal").call();
				if (rc != 0)
					logger.error("redirectRemoveLocal failed: serverId={}, roleId={}, instanceName={}, rc={}",
							serverId, roleId, instanceName, rc);
			}
		}
	}

	private void tryRedirectRemoveLocal(String instanceName, int serverId, long roleId) {
		var directService = providerApp.providerDirectService;
		if (directService == null)
			throw new IllegalStateException("ProviderApp is created without providerDirectService");
		if (providerApp.zeze.getConfig().getServerId() != serverId
				&& directService.providerByServerId.containsKey(serverId)) {
			var defaultOnline = getProviderWithOnline().getOnline();
			if (defaultOnline != null)
				defaultOnline.redirectRemoveLocal(serverId, roleId, instanceName);
		}
	}

	/**
	 * 踢掉某个玩家，
	 * 其中code参考BKick里面的常量定义，自定义的使用不同的值，不在预定义范围即可。
	 *
	 * @param roleId roleId
	 * @param code   error-code
	 * @param desc   description
	 */
	public void kick(long roleId, int code, String desc) {
		var online = _tOnlineShared.selectDirty(roleId);
		if (online != null)
			providerApp.providerService.kick(online.getLink().getLinkName(), online.getLink().getLinkSid(), code, desc);
	}

	private boolean isPreparedLogin(long roleId, String account, long version) {
		var online = getOnlineShared(roleId);
		return online != null && online.getAccount().equals(account)
				&& online.getLoginVersion() == version && online.getLogoutVersion() == version
				&& online.getLink().getState() == eOffline;
	}

	// 首次观察的会话代数跨事务重试保持不变；续办版本只在补登出提交后发布。
	private static final class LoginAttempt {
		private final boolean matchesBinding;
		private @Nullable Long observedVersion;
		private @Nullable Long committedLogoutVersion;

		private LoginAttempt(ProviderUserSession session, String onlineSetName, long roleId) {
			// 原生登录会改写 Dispatch 中的 OnlineSet，重试时仍须按入站绑定判断。
			matchesBinding = onlineSetName.equals(session.getOnlineSetName())
					&& Long.valueOf(roleId).equals(session.getRoleId());
		}

		private boolean observe(long version) {
			var observed = observedVersion;
			if (observed != null)
				return observed == version;
			observedVersion = version;
			return true;
		}
	}

	/**
	 * 在事务外将已认证的 Linkd 会话绑定到本 OnlineSet 中由业务校验过归属的角色。
	 * 与原生 {@link Login} 请求共用两阶段登录流程。旧会话先独立提交登出，异连接踢出旧连接，
	 * 同连接重登则清除原角色绑定。第二阶段绑定新会话并触发登录事件。
	 * <p>
	 * 调用方协议处理器需使用 {@link TransactionLevel#None}，自行在独立事务中完成角色校验/创建与快照回包。
	 * 当前请求的 session 保留入站快照，后续请求从 Linkd 获取新状态。
	 * <p>
	 * 新会话按全新登录清空 ReliableNotify 队列、订阅及索引。此入口跳过原生 {@link Login} RPC 应答和
	 * {@link SReliableNotify} 补发，由调用方发送业务响应。
	 *
	 * @return {@link Procedure#Success} 或登录失败码
	 * @throws IllegalStateException 当前存在事务上下文
	 */
	public long login(ProviderUserSession session, long roleId) {
		return processLogin(null, session, roleId, false, 0);
	}

	@TransactionLevelAnnotation(Level = TransactionLevel.None)
	@Override
	protected long ProcessLoginRequest(Login rpc) {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("Login/ReLogin must run outside a transaction");
		if (!AsyncSocket.ENABLE_PROTOCOL_LOG)
			logger.info("Login[{}]: {}", rpc.requireSender().getSessionId(), AsyncSocket.toStr(rpc.Argument));
		var onlineSet = getOnline(rpc.Argument.getOnlineSetName());
		if (onlineSet == null) {
			var session = ProviderUserSession.get(rpc);
			providerApp.providerService.kick(session.getLinkName(), session.getLinkSid(),
					BKick.ErrorOnlineSetName, "unknown OnlineSetName: '" + rpc.Argument.getOnlineSetName() + '\'');
			return 0;
		}
		return onlineSet.ProcessLoginRequestOnlineSet(rpc);
	}

	private long ProcessLoginRequestOnlineSet(Login rpc) {
		return processLogin(rpc, ProviderUserSession.get(rpc), rpc.Argument.getRoleId(), false, 0);
	}

	private long processLogin(@Nullable Protocol<?> rpc, ProviderUserSession session,
							  long roleId, boolean relogin, long confirmIndex) {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("Login/ReLogin must run outside a transaction");
		var attempt = new LoginAttempt(session, multiInstanceName, roleId);
		var actionName = rpc == null ? "Online.login" : (relogin ? "ProcessReLoginRequest" : "ProcessLoginRequest");
		long result = TaskSpec.ofProcedure(providerApp.zeze.newProcedure(
				() -> processLoginInTransaction(rpc, session, roleId, relogin, confirmIndex, attempt, null),
				actionName)).call();
		var logoutVersion = attempt.committedLogoutVersion;
		if (result != 0 || logoutVersion == null)
			return result;
		return TaskSpec.ofProcedure(providerApp.zeze.newProcedure(
				() -> processLoginInTransaction(rpc, session, roleId, relogin, confirmIndex, attempt, logoutVersion),
				actionName + "AfterLogout")).call();
	}

	private long processLoginInTransaction(@Nullable Protocol<?> rpc, ProviderUserSession session,
			long roleId, boolean relogin, long confirmIndex,
			LoginAttempt attempt, @Nullable Long expectedLogoutVersion) throws Exception {
		var socket = rpc != null ? rpc.getSender() : session.getLink();
		var connector = socket != null ? socket.getConnector() : null;
		if (socket == null || connector == null || socket.isClosed())
			return Procedure.Closed;
		var account = session.getAccount();
		if (account.isEmpty())
			return Procedure.AuthFail;
		if (rpc == null && session.isLogin() && !attempt.matchesBinding)
			return Procedure.LogicError;
		if (rpc != null) {
			var dispatch = ProviderImplement.localDispatch();
			if (dispatch != null)
				dispatch.Argument.setOnlineSetName(multiInstanceName); // 这里需要设置OnlineSetName,因为link此时还无法设置
		}
		if (expectedLogoutVersion != null && !isPreparedLogin(roleId, account, expectedLogoutVersion))
			return errorCode(ResultCodeLoginSuperseded);
		var onlineShared = getOrAddOnlineShared(roleId);

		var onlineAccount = onlineShared.getAccount();
		var isBound = !onlineAccount.isEmpty();
		if (!isBound)
			onlineShared.setAccount(account); // 原生登录依赖登录事件做进一步的角色归属验证,验证失败会回滚
		else if (!onlineAccount.equals(account))
			return Procedure.LogicError;

		if (!attempt.observe(onlineShared.getLoginVersion()))
			return errorCode(ResultCodeLoginSuperseded);

		var linkName = connector.getName();
		var linkSid = session.getLinkSid();
		if (expectedLogoutVersion == null && isBound && assignLogoutVersion(onlineShared)) {
			var logoutVersion = onlineShared.getLoginVersion();
			var oldLink = onlineShared.getLink();
			if (!isCurrentLink(oldLink, linkName, linkSid)) {
				var oldLinkName = oldLink.getLinkName();
				var oldLinkSid = oldLink.getLinkSid();
				var description = "duplicate role login: account=" + onlineAccount
						+ ", roleId=" + roleId + ", onlineSet=" + multiInstanceName;
				Transaction.whileCommit(() -> providerApp.providerService.kick(
						oldLinkName, oldLinkSid, BKick.ErrorDuplicateLogin, description));
			} else if (attempt.matchesBinding) {
				// 在补登出提交时清除，续办失败后再清可能覆盖已成功的竞争登录。
				clearUserStateOnCommit(socket, linkSid);
			}
			var ret = logoutTrigger(roleId, relogin ? LogoutReason.RE_LOGIN : LogoutReason.LOGIN);
			if (ret != 0)
				return ret;
			// 重试或回滚不能留下待续办标记。
			Transaction.whileCommit(() -> attempt.committedLogoutVersion = logoutVersion);
			return Procedure.Success;
		}

		// 开始登录流程，先准备本服 _tlocal 与 link-state。
		var isAdd = new boolean[1];
		var isAddOut = new OutObject<>(false);
		var local = _tlocal.getOrAdd(roleId, isAddOut);
		isAdd[0] = Boolean.TRUE.equals(isAddOut.value);
		Transaction.whileCommit(() -> putLocalActiveTime(roleId));
		if (isAdd[0])
			Transaction.whileCommit(verifyLocalCount::incrementAndGet);
		var loginVersion = onlineShared.getLoginVersion() + 1;
		local.setLoginVersion(loginVersion);
		onlineShared.setLoginVersion(loginVersion);
		var bLink = new BLink(linkName, linkSid, eLogined);
		onlineShared.setLink(bLink);
		local.setLink(bLink);

		Transaction.whileCommit(() -> {
			var setUserState = new SetUserState();
			setUserState.Argument.setLinkSid(linkSid);
			setUserState.Argument.getUserState().setOnlineSetName(multiInstanceName);
			setUserState.Argument.getUserState().setContext(String.valueOf(roleId));
			socket.Send(setUserState); // 直接使用link连接。
		});

		var online = getOrAddOnline(roleId);
		if (!relogin) {
			online.getReliableNotifyMark().clear();
			openQueue(roleId).clear();
			online.setReliableNotifyConfirmIndex(0);
			online.setReliableNotifyIndex(0);
		}

		online.setServerId(providerApp.zeze.getConfig().getServerId());

		// 先登记应答，再触发登录事件及可靠通知同步，保持提交时的发送顺序。
		if (rpc != null)
			session.respond(rpc);
		if (!relogin)
			return loginTrigger(account, roleId);
		var ret = reloginTrigger(account, roleId);
		if (ret != 0)
			return ret;

		var syncResultCode = reliableNotifySync(roleId, session, confirmIndex);
		if (syncResultCode != ResultCodeSuccess)
			return errorCode(syncResultCode);

		return Procedure.Success;
	}

	@TransactionLevelAnnotation(Level = TransactionLevel.None)
	@Override
	protected long ProcessReLoginRequest(ReLogin rpc) {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("Login/ReLogin must run outside a transaction");
		if (!AsyncSocket.ENABLE_PROTOCOL_LOG)
			logger.info("ReLogin[{}]: {}", rpc.requireSender().getSessionId(), AsyncSocket.toStr(rpc.Argument));
		var onlineSet = getOnline(rpc.Argument.getOnlineSetName());
		if (onlineSet == null) {
			var session = ProviderUserSession.get(rpc);
			providerApp.providerService.kick(session.getLinkName(), session.getLinkSid(),
					BKick.ErrorOnlineSetName, "unknown OnlineSetName: '" + rpc.Argument.getOnlineSetName() + '\'');
			return 0;
		}
		return onlineSet.ProcessReLoginRequestOnlineSet(rpc);
	}

	protected long ProcessReLoginRequestOnlineSet(ReLogin rpc) {
		return processLogin(rpc, ProviderUserSession.get(rpc), rpc.Argument.getRoleId(), true,
				rpc.Argument.getReliableNotifyConfirmIndex());
	}

	@Override
	protected long ProcessLogoutRequest(Logout rpc) throws Exception {
		if (!AsyncSocket.ENABLE_PROTOCOL_LOG)
			logger.info("Logout[{}]: {}", rpc.requireSender().getSessionId(), AsyncSocket.toStr(rpc.Argument));
		var session = ProviderUserSession.get(rpc);
		var onlineSet = getOnline(session.getOnlineSetName());
		return onlineSet != null ? onlineSet.ProcessLogoutRequestOnlineSet(rpc) : 0; // skip logout error
	}

	protected long ProcessLogoutRequestOnlineSet(Logout rpc) throws Exception {
		var session = ProviderUserSession.get(rpc);
		if (session.getRoleId() == null)
			return errorCode(ResultCodeNotLogin);

		var ret = localLogout(session.getRoleId(), rpc.getSender(), session.getLinkSid());
		if (ret != 0)
			return ret;
		session.respond(rpc);
		// 在 OnLinkBroken 时处理。可以同时处理网络异常的情况。
		return Procedure.Success;
	}

	public long localLogout(long roleId) throws Exception {
		var onlineShared = _tOnlineShared.get(roleId);
		if (onlineShared == null)
			return Procedure.LogicError;
		var linkSid = onlineShared.getLink().getLinkSid();
		var link = providerApp.providerService.getLinks().get(onlineShared.getLink().getLinkName());
		if (null == link)
			return Procedure.LogicError;
		return localLogout(roleId, link.getSocket(), linkSid);
	}

	private long localLogout(long roleId, @Nullable AsyncSocket link, long linkSid) throws Exception {
		if (null == link)
			return Procedure.LogicError;
		var onlineShared = getLoginOnlineShared(roleId);
		if (onlineShared != null) {
			if (!isCurrentLink(onlineShared, link, linkSid))
				return errorCode(ResultCodeNotLogin);
			if (assignLogoutVersion(onlineShared)) {
				var ret = logoutTrigger(roleId, LogoutReason.LOGOUT);
				if (ret != 0)
					return ret;
				// 到这里online被删除了。
			}
		}
		// 先设置状态，再发送Logout结果。
		clearUserStateOnCommit(link, linkSid);
		return 0;
	}

	private static void clearUserStateOnCommit(AsyncSocket link, long linkSid) {
		Transaction.whileCommit(() -> {
			var setUserState = new SetUserState();
			setUserState.Argument.setLinkSid(linkSid);
			link.Send(setUserState); // 直接使用link连接。
		});
	}

	private static boolean isCurrentLink(BOnlineShared onlineShared, AsyncSocket link, long linkSid) {
		var current = onlineShared.getLink();
		return current.getLinkSid() == linkSid && current.getLinkName().equals(ProviderService.getLinkName(link));
	}

	private static boolean isCurrentLink(BLink current, String linkName, long linkSid) {
		return current.getLinkSid() == linkSid && current.getLinkName().equals(linkName);
	}

	private int reliableNotifySync(long roleId, ProviderUserSession session,
								   long reliableNotifyConfirmCount) throws Exception {
		return reliableNotifySync(roleId, session, reliableNotifyConfirmCount, true);
	}

	private int reliableNotifySync(long roleId, ProviderUserSession session,
								   long index, boolean sync) throws Exception {
		var online = getOrAddOnline(roleId);
		var queue = openQueue(roleId);
		if (index < online.getReliableNotifyConfirmIndex()
				|| index > online.getReliableNotifyIndex()
				|| index - online.getReliableNotifyConfirmIndex() > queue.size()) {
			return ResultCodeReliableNotifyConfirmIndexOutOfRange;
		}

		int confirmCount = (int)(index - online.getReliableNotifyConfirmIndex());
		for (int i = 0; i < confirmCount; i++)
			queue.poll();
		if (sync) {
			var notify = new SReliableNotify(new BReliableNotify(index));
			queue.walk((nodeId, bNotify) -> {
				notify.Argument.getNotifies().add(bNotify.getFullEncodedProtocol());
				return true;
			});
			session.respond(notify);
		}
		online.setReliableNotifyConfirmIndex(index);
		return ResultCodeSuccess;
	}

	@Override
	protected long ProcessReliableNotifyConfirmRequest(ReliableNotifyConfirm rpc) throws Exception {
		var session = ProviderUserSession.get(rpc);
		var onlineSet = getOnline(session.getOnlineSetName());
		if (onlineSet == null) {
			logger.warn("ProcessReliableNotifyConfirmRequest online set not found {}", session.getOnlineSetName());
			return 0;
		}
		return onlineSet.ProcessReliableNotifyConfirmRequestOnlineSet(rpc);
	}

	protected long ProcessReliableNotifyConfirmRequestOnlineSet(ReliableNotifyConfirm rpc) throws Exception {
		var session = ProviderUserSession.get(rpc);
		var roleId = session.getRoleId();
		if (roleId == null)
			return errorCode(ResultCodeNotLogin);
		var shared = getLoginOnlineShared(roleId);
		var link = rpc.getSender();
		if (shared == null || link == null || !isCurrentLink(shared, link, session.getLinkSid()))
			return errorCode(ResultCodeNotLogin);
		var online = getLoginOnline(roleId);
		if (online == null)
			return errorCode(ResultCodeNotLogin);

		session.respond(rpc); // 同步前提交。

		var syncResultCode = reliableNotifySync(session.getRoleId(), session,
				rpc.Argument.getReliableNotifyConfirmIndex(), rpc.Argument.isSync());
		if (syncResultCode != ResultCodeSuccess)
			return errorCode(syncResultCode);

		return Procedure.Success;
	}

	/**
	 * 动态绑定模块。返回 true 仅表示在线记录存在且已登记在事务提交后发送 Bind，不代表 linkd 已送达。
	 */
	public boolean bindDynamic(long roleId, int ... moduleIds) {
		var bean = getLoginOnlineShared(roleId);
		if (null == bean)
			return false;
		var link = bean.getLink();

		Transaction.whileCommit(() -> {
			var connector = providerApp.providerService.getLinks().get(link.getLinkName());
			var socket = connector == null ? null : connector.getSocket();
			if (socket == null) {
				logger.warn("bindDynamic: link miss. linkName={}, roleId={}, moduleIds={}",
						link.getLinkName(), roleId, java.util.Arrays.toString(moduleIds));
				return;
			}
			var bind = new Zeze.Builtin.Provider.Bind();
			bind.Argument.getLinkSids().add(link.getLinkSid());
			for (var moduleId : moduleIds) {
				bind.Argument.getModules().put(moduleId, new BModule.Data(
						BModule.ChoiceTypeDefault, true));
			}
			// 仅对同步发送失败（如连接关闭）记告警。
			if (bind.SendForWait(socket).isCompletedExceptionally())
				logger.warn("bindDynamic: send fail. linkName={}, roleId={}, moduleIds={}",
						link.getLinkName(), roleId, java.util.Arrays.toString(moduleIds));
		});
		return true;
	}
}
