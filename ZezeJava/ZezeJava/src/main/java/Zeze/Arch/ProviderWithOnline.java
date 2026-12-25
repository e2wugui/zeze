package Zeze.Arch;

import Zeze.AppBase;
import Zeze.Builtin.Provider.LinkBroken;
import Zeze.Transaction.Procedure;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;

/**
 * 带在线表的 Provider 实现模板：组合 Arch.Online，处理 LinkBroken 下线与负载上报。
 */
public class ProviderWithOnline extends ProviderImplement {
	protected @Nullable Online online; // 需要外面初始化。App.Start.
	private @Nullable ProviderLoadWithOnline load;

	public @Nullable Online getOnline() {
		return online;
	}

	@Override
	public @Nullable ProviderLoadWithOnline getLoad() {
		return load;
	}

	@Override
	protected long ProcessLinkBroken(LinkBroken p) throws Exception {
		// 目前仅需设置online状态。
		if (!p.Argument.getUserState().getContext().isEmpty()) {
			var o = online;
			if (o == null)
				throw new IllegalStateException("ProviderWithOnline online is not initialized");
			return o.linkBroken(p.Argument.getAccount(), p.Argument.getUserState().getContext(),
					ProviderService.getLinkName(p.requireSender()), p.Argument.getLinkSid());
		}
		return Procedure.Success;
	}

	public void create(AppBase app) throws Exception {
		online = Online.create(app);
		online.Initialize(app);
		load = new ProviderLoadWithOnline(online);
		var config = app.requireZeze().getConfig();
		load.getOverload().register(Task.getThreadPool(), config);
	}

	public void start() {
		var l = load;
		if (l == null)
			throw new IllegalStateException("ProviderWithOnline load is not initialized");
		var o = online;
		if (o == null)
			throw new IllegalStateException("ProviderWithOnline online is not initialized");
		l.start();
		o.start();
	}

	@Override
	public void stop() throws Exception {
		if (online != null)
			online.stop();
		if (load != null)
			load.stop();
	}
}
