package Zeze.Dbh2;

import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

public class TestPhysicalTableName {
	@Test
	void rejectInvalidNameBeforeCreateOrSharedReference() throws Exception {
		var manager = mock(Dbh2AgentManager.class);
		when(manager.openDatabase(anyString(), anyString())).thenReturn(mock(MasterAgent.class));
		var conf = new Config.DatabaseConf();
		conf.setDatabaseUrl("dbh2://127.0.0.1:1/db");
		var db = new Database(null, manager, conf);
		db.start();
		try {
			clearInvocations(manager);
			for (var name : new String[]{"prefix___", "", ".", "..", "p___a/b", "a:b"})
				assertThrows(IllegalArgumentException.class, () -> db.openTable(name, 1), name);
			verifyNoInteractions(manager);
			var field = Database.class.getDeclaredField("tables");
			field.setAccessible(true);
			assertTrue(((java.util.Map<?, ?>)field.get(db)).isEmpty());
		} finally {
			db.close();
		}
	}
}
