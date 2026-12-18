package Zeze;

import harness.Fast;
import org.junit.jupiter.api.Test;
import Zeze.Config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// FND8-19：GlobalCacheManagersConf节点存在但无<host>（或host name全空白）时，
// toString产出""或";"静默降级为无GCM模式——明确opt-in的部署失去跨进程锁协调，
// 且多空白host（";"）连主流后端的setInUse启动互斥兜底都被绕过。parse的转换点
// 必须按消费语义过滤后判空fail-fast；直接属性空串（单机标准写法）不受影响。
@Fast
public class TestGlobalCacheManagersConfEmpty {

	@Test
	public void testEmptyNodeThrows() {
		var ex = assertThrows(IllegalStateException.class, () ->
				TestConfigGlobalCacheManagersConfMissing.parseXml("<zeze GlobalCacheManagerHostNameOrAddress=\"GlobalCacheManagersConf\">"
						+ "<GlobalCacheManagersConf/>"
						+ "</zeze>"));
		assertTrue(ex.getMessage().contains("GlobalCacheManagersConf"), ex::getMessage);
	}

	/** 单个空白name：toString()==""，与漏写host同型。 */
	@Test
	public void testSingleBlankHostThrows() {
		assertThrows(IllegalStateException.class, () ->
				TestConfigGlobalCacheManagersConfMissing.parseXml("<zeze GlobalCacheManagerHostNameOrAddress=\"GlobalCacheManagersConf\">"
						+ "<GlobalCacheManagersConf><host name=\"  \"/></GlobalCacheManagersConf>"
						+ "</zeze>"));
	}

	/** >=2个空白name：toString()==";"非blank，isBlank检查封不住的变体（更静默：连
	 * setInUse互斥都被绕过），过滤后判空必须拒绝。 */
	@Test
	public void testMultipleBlankHostsThrows() {
		assertThrows(IllegalStateException.class, () ->
				TestConfigGlobalCacheManagersConfMissing.parseXml("<zeze GlobalCacheManagerHostNameOrAddress=\"GlobalCacheManagersConf\">"
						+ "<GlobalCacheManagersConf>"
						+ "<host name=\"\"/><host name=\" \"/>"
						+ "</GlobalCacheManagersConf>"
						+ "</zeze>"));
	}

	/** 正常host不受影响：hasGlobal()==true且值按";"连接。 */
	@Test
	public void testValidHostsUnaffected() throws Exception {
		var config = TestConfigGlobalCacheManagersConfMissing.parseXml("<zeze GlobalCacheManagerHostNameOrAddress=\"GlobalCacheManagersConf\">"
				+ "<GlobalCacheManagersConf>"
				+ "<host name=\" 127.0.0.1:11000 \"/><host name=\"127.0.0.1:11001\"/>"
				+ "</GlobalCacheManagersConf></zeze>");
		assertEquals("127.0.0.1:11000;127.0.0.1:11001", config.getGlobalCacheManagerHostNameOrAddress());
		assertTrue(config.hasGlobal());
	}

	/** 直接属性空串/缺属性=单机模式标准写法：不得抛（fail-fast只在opt-in路径触发）。 */
	@Test
	public void testDirectEmptyAttributeUnaffected() throws Exception {
		var config = TestConfigGlobalCacheManagersConfMissing.parseXml("<zeze GlobalCacheManagerHostNameOrAddress=\"\"/>");
		assertFalse(config.hasGlobal());
		var config2 = TestConfigGlobalCacheManagersConfMissing.parseXml("<zeze/>");
		assertFalse(config2.hasGlobal());
	}
}
