package Zeze;

import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Config.setCheckpointPeriod 无下界校验：程序化配置 0/负值后检查点线程
 * cond.await(非正时长) 立即返回，主循环无 sleep 忙转（CPU 100%）；
 * XML 路径 parse 对同样输入显式抛错，setter 侧静默放过。
 *
 * 修复：setter 对齐下界语义，非法值（&lt;1000ms）warn 并夹紧到 1000ms。
 */
@Fast
public class TestConfigCheckpointPeriodClamp {

	@ParameterizedTest
	@CsvSource({"0,1000", "-5,1000", "999,1000", "1000,1000", "60000,60000"})
	public void checkpointPeriodHasOneSecondMinimum(int value, int expected) {
		var conf = new Config();
		conf.setCheckpointPeriod(value);
		Assertions.assertEquals(expected, conf.getCheckpointPeriod());
	}
}
