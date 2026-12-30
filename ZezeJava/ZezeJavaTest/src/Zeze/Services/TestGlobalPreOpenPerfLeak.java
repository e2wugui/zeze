package Zeze.Services;

import org.jspecify.annotations.Nullable;

import javax.xml.parsers.DocumentBuilderFactory;

import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import Zeze.Services.GlobalCoordinatorServer;
import Zeze.Util.Task;

/**
 * FND17 svc-01回归：GlobalCoordinator同步/异步版start()的pre-open段（Config.parseCustomize /
 * new ServerService / AddFactoryHandle，open=true之前）抛出时，stop()以!open早退，
 * 先行创建的GlobalCoordinatorPerf的1s周期报告任务永久泄漏（唯一取消点close()不可达）。
 * 修复后perf创建移到open之后（try区内，失败路径既有stop()收尾覆盖）。
 * 构造性场景：向config.customizes注入带非法整型属性的GlobalCoordinator元素，
 * parseCustomize的Integer.parseInt抛NumberFormatException（反射观察泄漏态）——
 * 修复前本用例红（perf残留非null），修复后绿（perf为null）。
 */
@Fast
public class TestGlobalPreOpenPerfLeak {

	@Test
	public final void testAsyncPreOpenFailureNoPerfLeak() throws Exception {
		Task.tryInitThreadPool();
		var global = new GlobalCoordinatorServer();
		var invalid = badConfig();
		Assertions.assertThrows(NumberFormatException.class, () -> global.start(null, 0, invalid));
		Assertions.assertNull(perfOf(global), "pre-open失败后不得保留perf实例");
		Assertions.assertFalse(openOf(global), "pre-open失败后open仍为false");
	}

	/** GlobalCoordinator定制节带非法整型属性：parseCustomize内Integer.parseInt必抛。 */
	private static Zeze.Config badConfig() throws Exception {
		var conf = new Zeze.Config();
		var doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
		var e = doc.createElement("GlobalCoordinator");
		e.setAttribute("InitialCapacity", "not-a-number");
		conf.getCustomizes().put("GlobalCoordinator", e);
		return conf;
	}

	private static @Nullable Object perfOf(Object global) throws Exception {
		var field = global.getClass().getDeclaredField("perf");
		field.setAccessible(true);
		return field.get(global);
	}

	private static boolean openOf(Object global) throws Exception {
		var field = global.getClass().getDeclaredField("open");
		field.setAccessible(true);
		return field.getBoolean(global);
	}
}
