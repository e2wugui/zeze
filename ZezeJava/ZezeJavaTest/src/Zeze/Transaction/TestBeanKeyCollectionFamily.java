package Zeze.Transaction;

import Zeze.Builtin.AutoKey.BSeedKey;
import Zeze.Builtin.GlobalCacheManagerWithRaft.BReduceParam;
import Zeze.Transaction.Collections.BeanKeyMeta;
import Zeze.Transaction.Collections.List1Meta;
import Zeze.Transaction.Collections.Map1Meta;
import Zeze.Transaction.Collections.SortedMap1Meta;
import Zeze.Transaction.GTable.GTable1;
import Zeze.Util.Id128;
import demo.Module1.AutoKey;
import demo.Module1.tAutokey;
import harness.Fast;
import org.junit.jupiter.api.Test;
import rocksdynamic.Fixture.LegacyDecodeKey;
import rocksdynamic.Fixture.LegacyDecodeParent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestBeanKeyCollectionFamily {
	@Test
	public void generatedTableDecodesItsKeyWithoutRegisteringAFieldLog() {
		var table = new tAutokey();
		var batch = new LogRegistration();
		table.registerLogs(batch);
		assertFalse(batch.factories.containsKey(BeanKeyMeta.get(AutoKey.class).logTypeId));
		var key = new AutoKey("page", 8L);
		assertEquals(key, table.decodeKey(table.encodeKey(key)));
	}

	@Test
	public void childBeanStillRegistersItsOwnKeyField() {
		var batch = new LogRegistration();
		LegacyDecodeParent.registerLogs(batch);
		assertTrue(batch.factories.containsKey(BeanKeyMeta.get(LegacyDecodeKey.class).logTypeId));
	}

	@Test
	public void externalBeanKeyIncludedWithoutGeneratedSchema() {
		var batch = new LogRegistration();
		BReduceParam.registerLogs(batch);
		assertTrue(batch.factories.containsKey(BeanKeyMeta.get(Id128.class).logTypeId));
	}

	@Test
	public void beanKeyValuesUseFamilyOneMetas() {
		var batch = new LogRegistration();
		batch.register(List1Meta.get(BSeedKey.class));
		batch.register(Map1Meta.get(String.class, BSeedKey.class));
		batch.register(SortedMap1Meta.get(Long.class, BSeedKey.class));
		var grid = GTable1.getFactory(String.class, Long.class, BSeedKey.class);
		batch.register(grid.getPmapMeta());
		batch.register(grid.getBmapMeta());
		var logs = batch.factories;
		assertTrue(logs.containsKey(List1Meta.get(BSeedKey.class).logTypeId));
		assertTrue(logs.containsKey(Map1Meta.get(String.class, BSeedKey.class).logTypeId));
		assertTrue(logs.containsKey(SortedMap1Meta.get(Long.class, BSeedKey.class).logTypeId));
		assertTrue(logs.containsKey(grid.getPmapMeta().logTypeId));
		assertTrue(logs.containsKey(grid.getBmapMeta().logTypeId));
		assertFalse(logs.containsKey(BeanKeyMeta.get(BSeedKey.class).logTypeId));
	}
}
