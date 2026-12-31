package Zeze.Dbh2;
import Zeze.Builtin.Dbh2.Master.*;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Config;
import Zeze.Util.Task;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

public class TestRebuildCount {
	static class Agent extends MasterAgent {
		volatile int count = -1;
		boolean ready;
		Agent() { super(new Config()); }
		@Override public BRegisterResult.Data register(String host, int port, int n) {
			count = n;
			var result = new BRegisterResult.Data();
			var item = new BDbh2Config.Data();
			item.setDatabase("db");
			item.setTable("t");
			item.setRaftConfig("""
			<raft Name="127.0.0.1_19000">
				<node Host="127.0.0.1" Port="19000" ProxyHost="127.0.0.1" ProxyPort="19010"/>
				<node Host="127.0.0.1" Port="19001" ProxyHost="127.0.0.1" ProxyPort="19011"/>
				<node Host="127.0.0.1" Port="19002" ProxyHost="127.0.0.1" ProxyPort="19012"/>
			</raft>
			""");
			result.getDbh2Configs().add(item);
			return result;
		}
		@Override public void setDbh2Ready() {
			assertEquals(1, count);
			ready = true;
		}
		@Override public void reportBucketCount(int n) { count = n; }
	}
	@Test void reportsRebuiltCountBeforeReady(@TempDir Path dir) throws Exception {
		Task.tryInitThreadPool();
		var config = Files.writeString(dir.resolve("manager.xml"), "<zeze/>");
		var manager = new Dbh2Manager(dir.resolve("home").toString(), config.toString());
		var original = manager.getMasterAgent();
		var field = Dbh2Manager.class.getDeclaredField("masterAgent");
		field.setAccessible(true);
		var a = new Agent();
		field.set(manager, a);
		try {
			var register = Dbh2Manager.class.getDeclaredMethod("registerToMaster");
			register.setAccessible(true);
			register.invoke(manager);
			var buckets = Dbh2Manager.class.getDeclaredField("dbh2s");
			buckets.setAccessible(true);
			assertEquals(1, ((java.util.Map<?,?>)buckets.get(manager)).size());
			assertTrue(a.ready);
			assertEquals(1, a.count);
		} finally {
			a.stop();
			field.set(manager, original);
			manager.stop();
		}
	}
}
