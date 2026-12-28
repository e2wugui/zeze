package Zeze.Raft;

import Zeze.Raft.RocksRaft.LogTypeId;
import Zeze.Util.StableHash;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Fast
public class TestStableTypeIds {
	@Test
	public void generatedAndRuntimeIdsAgree() {
		// 固定旧版编号，避免生成端和运行时同时改变时漏报。
		assertEquals(8938842985743725466L, StableHash.hash64("codecbench.zeze.BMove"));
		assertEquals(2053390294651156030L, StableHash.hash64("Zeze.测试.玩家"));
		assertEquals(-443175511, StableHash.hash32("Zeze.测试.玩家"));
	}

	@Test
	public void genericLogIdsPreserveTypeNamesAndSeparators() {
		long list = StableHash.hash64("Zeze.Raft.RocksRaft.LogList1<");
		long map = StableHash.hash64("Zeze.Raft.RocksRaft.LogMap1<");
		assertEquals(1607505957, LogTypeId.hashLog(list, Integer.class));
		assertEquals(-1541261220, LogTypeId.hashLog(map, Integer.class, Long.class));
	}
}
