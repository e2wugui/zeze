package Zeze.Transaction;

import org.jspecify.annotations.Nullable;

import static org.junit.jupiter.api.Assertions.assertEquals;

import Zeze.Config;
import Zeze.Transaction.DatabaseMySql;
import Zeze.Transaction.DatabaseRelationalMapping;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** MySQL 关系映射的字符串主键须区分大小写和尾随空格。这里只检查建表类型，不连接数据库。 */
@Fast
public class TestMysqlKeyStringTypeCollate {
	private DatabaseMySql db;

	@BeforeEach
	public void setUp() {
		var conf = new Config.DatabaseConf();
		conf.setDatabaseType(Config.DbType.MySql);
		conf.setDatabaseUrl("jdbc:mysql://127.0.0.1:1/t2_f2_no_connect");
		conf.setDruidConf(new Config.DruidConf());
		conf.setDisableOperates(true); // 不创建 Operates（其构造会连库建表/过程）
		db = new DatabaseMySql(null, conf);
	}

	@AfterEach
	public void tearDown() {
		db.close();
	}

	@Test
	public void testKeyStringTypeHasBinaryCollation() {
		assertEquals("VARCHAR(256) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin", db.getKeyStringType(),
				"MySQL string key 列必须显式使用 NO PAD 二进制排序规则");
	}

	@Test
	public void testDefaultKeyStringTypeUnchanged() {
		// 接口默认值保持不变（PostgreSQL 依赖它：text 等值恒为字节精确，无需覆写）。
		DatabaseRelationalMapping mapping = new DatabaseRelationalMapping() {
			@Override
			@SuppressWarnings("DataFlowIssue") // 此 fake 仅调用默认 key 类型，不会打开关系表。
			public Zeze.Transaction.Database.Table openRelationalTable(String name) {
				return null;
			}

			@Override
			@SuppressWarnings("DataFlowIssue") // 此 fake 仅调用默认 key 类型，不读取 SQL 字段映射。
			public java.util.Map<String, String> getSqlTypeMap() {
				return null;
			}
		};
		assertEquals("VARCHAR(256)", mapping.getKeyStringType());
	}
}
