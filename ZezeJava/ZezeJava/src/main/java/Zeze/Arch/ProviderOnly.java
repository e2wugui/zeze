package Zeze.Arch;


import Zeze.AppBase;
import Zeze.Builtin.Provider.LinkBroken;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;

/**
 * 不带在线功能的纯 Provider 实现模板：仅做负载上报，忽略 LinkBroken。
 */
public class ProviderOnly extends ProviderImplement {
	private @Nullable ProviderLoadOnly load;

	@Override
	public @Nullable ProviderLoadOnly getLoad() {
		return load;
	}

	@Override
	protected long ProcessLinkBroken(LinkBroken p) {
		return 0;
	}

	public void create(AppBase app) {
		var zeze = app.requireZeze();
		load = new ProviderLoadOnly(zeze);
		var config = zeze.getConfig();
		load.getOverload().register(Task.getThreadPool(), config);
	}

	public void start() {
		var l = load;
		if (l == null)
			throw new IllegalStateException("ProviderOnly is not created");
		l.start();
	}

	@Override
	public void stop() throws Exception {
		if (load != null)
			load.stop();
	}
}
