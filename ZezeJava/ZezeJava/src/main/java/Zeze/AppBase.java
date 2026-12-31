package Zeze;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Arch.Gen.GenModule;
import Zeze.Metadata.DynamicRegistry;
import Zeze.Metadata.Schema;
import Zeze.Netty.HttpServer;
import org.jspecify.annotations.Nullable;

/**
 * 应用基类：提供模块表、动态扩展和服务访问。应用启停由 ManagedApp 负责。
 */
public abstract class AppBase extends ReentrantLock {
	private final @Nullable HttpServer httpServer;

	protected AppBase() {
		this(null);
	}

	protected AppBase(@Nullable HttpServer httpServer) {
		this.httpServer = httpServer;
	}

	public abstract @Nullable Application getZeze();

	public final Application requireZeze() {
		var app = getZeze();
		if (app == null)
			throw new IllegalStateException("AppBase Zeze is not initialized");
		return app;
	}

	/** 按模块类清单注册静态动态扩展并实例化模块（含按需装载/生成 redirect 子类）。 */
	public IModule[] createModules(Class<?>[] moduleClasses) {
		var zeze = getZeze();
		for (var moduleClass : moduleClasses) {
			var def = Schema.moduleDefOf(moduleClass);
			if (def == null || def.extensions().isEmpty())
				continue;
			if (zeze != null)
				zeze.registerExtensions(def.extensions());
			else
				DynamicRegistry.registerExtensions(def.extensions());
		}
		return GenModule.instance.createRedirectModules(this, moduleClasses);
	}

	// 模块表由框架管理。
	protected final ConcurrentHashMap<String, Zeze.IModule> modules = new ConcurrentHashMap<>();

	public ConcurrentMap<String, IModule> getModules() {
		return modules;
	}

	public void addModule(IModule module) {
		modules.put(module.getName(), module);
	}

	public void removeModule(IModule module) {
		modules.remove(module.getName());
	}

	public void removeModule(String moduleName) {
		modules.remove(moduleName);
	}

	public void createZeze(@Nullable Config config) throws Exception {
		throw new UnsupportedOperationException();
	}

	@SuppressWarnings("RedundantThrows")
	public void createService() throws Exception {
		throw new UnsupportedOperationException();
	}

	public void createModules() throws Exception {
		throw new UnsupportedOperationException();
	}

	/**
	 * 兼容扩展点：默认空实现，不抛出异常。
	 */
	public void startLastModules() throws Exception {
	}

	public @Nullable HttpServer getHttpServer() {
		return httpServer;
	}

	public final HttpServer requireHttpServer() {
		var hs = getHttpServer();
		if (hs == null)
			throw new IllegalStateException("AppBase HttpServer is not initialized");
		return hs;
	}
}
