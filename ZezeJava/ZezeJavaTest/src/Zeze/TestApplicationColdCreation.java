package Zeze;

import java.nio.file.Files;
import java.nio.file.Path;
import Zeze.Component.TestBean;
import Zeze.Metadata.DynamicRegistry;
import Zeze.Metadata.Schema;
import Zeze.Net.ConnectorConf;
import Zeze.Net.ServiceConf;
import Zeze.Services.ServiceManager.Agent;
import Zeze.Util.Task;
import harness.Fast;
import harness.FastServerIds;
import harness.ForkedJvm;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@Fast
@ForkedJvm(timeoutSeconds = 60)
public class TestApplicationColdCreation {
	@Test
	void discardedInstancesDoNotAcquireRuntimeResources() throws Exception {
		assertNull(Task.getThreadPoolOrNull());
		var config = new Config();
		config.setServerId(FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
		var db = new Config.DatabaseConf();
		db.setDatabaseType(Config.DbType.RocksDb);
		db.setDatabaseUrl("cold-rocks");
		config.getDatabaseConfMap().put("", db);
		var service = new ServiceConf();
		var connector = new ConnectorConf("127.0.0.1", 1, true);
		service.addConnector(connector);
		config.getServiceConfMap().put(Agent.defaultServiceName, service);

		// 故意不 stop。相同配置必须还能构造另一个实例，且不会绑定调用方的连接。
		var first = new Application("cold", config);
		var registry = new DynamicRegistry(Schema.dynamicBeanOnly("test.cold").extensible().build());
		first.registerExtensions(Schema.module().extend(registry, TestBean.SCHEMA).build().extensions());
		assertNull(registry.create(new TestBean().typeId()));
		new Zeze.Arch.ProviderApp(first);
		assertNotNull(first.getTimer());
		assertNotNull(first.getSafeBatch());
		var second = new Application("cold", config);
		assertNotSame(first.requireServiceManager(), second.requireServiceManager());
		assertSame(config, first.getConfig());
		assertSame(connector, service.findConnector("127.0.0.1", 1));
		assertNull(first.requireServiceManager().getThreading());
		assertNull(Application.getAppInstance("cold"));
		assertFalse(Files.exists(Path.of("cold-rocks")));
		assertFalse(Files.exists(Path.of("zeze_local_" + config.getServerId())));
		try (var files = Files.list(Path.of("."))) {
			assertFalse(files.anyMatch(p -> p.toString().endsWith(".zeze.pal")));
		}
		assertNull(Task.getThreadPoolOrNull());
	}
}
