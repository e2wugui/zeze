package Zeze.Raft;

import Zeze.Raft.RaftConfig;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND5-14 回归：BackgroundApplyCount配置0/负数未校验——LogSequence后台apply
 * 路径tryApply(count=0)一条不应用且lastApplied==lastIndex退出条件永不成，
 * 无限yield忙轮询、applyFuture永不完成、Raft.shutdown的await挂死。
 * 修复：verify() fail-fast（对齐既有三项校验口径）。
 * FND6-09（FND5-14姊妹）：ElectionRandomMax配置0/负数同型未校验——
 * getElectionTimeout的Random.nextInt(n<=0)抛IllegalArgumentException被定时器吞掉，
 * 节点永不选举且AppendEntries无应答，静默僵死。verify() 同口径 fail-fast。
 */
@Fast
public class TestRaftConfigBackgroundApplyVerify {

	private static String xml(String extra) {
		return """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="bg-apply-verify"%s>
				<node Host="127.0.0.1" Port="23001"/>
				<node Host="127.0.0.1" Port="23002"/>
				<node Host="127.0.0.1" Port="23003"/>
				</raft>
				""".formatted(extra);
	}

	private static void assertPositiveOnly(String property) {
		for (int invalid : new int[]{0, -1}) {
			var attr = " " + property + "=\"" + invalid + "\"";
			Assertions.assertThrows(IllegalStateException.class, () -> RaftConfig.loadFromString(xml(attr)).verify(), attr);
		}
		Assertions.assertDoesNotThrow(() -> RaftConfig.loadFromString(xml(" " + property + "=\"1\"")).verify(), property);
	}

	@Test
	public void testZeroAndNegativeRejected() {
		assertPositiveOnly("BackgroundApplyCount");
	}

	@Test
	public void testElectionRandomMaxZeroAndNegativeRejected() {
		assertPositiveOnly("ElectionRandomMax");
	}

	@Test
	public void testUniqueRequestExpiredDaysZeroAndNegativeRejected() {
		assertPositiveOnly("UniqueRequestExpiredDays");
		Assertions.assertDoesNotThrow(() -> RaftConfig.loadFromString(xml(" UniqueRequestExpiredDays=\"30\"")).verify());
	}

	@Test
	public void testDefaultAndValidPass() {
		Assertions.assertDoesNotThrow(() -> RaftConfig.loadFromString(xml("")).verify(),
				"默认值（500）必须通过");
		Assertions.assertDoesNotThrow(() -> RaftConfig.loadFromString(xml(" BackgroundApplyCount=\"100\"")).verify(),
				"合法值必须通过");
	}
}
