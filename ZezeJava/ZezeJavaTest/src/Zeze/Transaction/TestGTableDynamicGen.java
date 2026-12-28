package Zeze.Transaction;

import org.junit.jupiter.api.Test;

import demo.ModuleGTable.BValue;
import demo.ModuleGTable.Bean1Family;
import harness.Fast;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证生成的 GTable 工厂和动态单元格。 */
@Fast
public class TestGTableDynamicGen {

	@Test
	public void testGeneratedGTablePutGetDynamic() {
		// 对齐TestFnd833手写宿主的put/get形态：经生成factory构建的GTable2可正常读写DynamicBean
		var v = assertDoesNotThrow(BValue::new, "生成factory必须可初始化");
		assertNotNull(v.getGTable3());
		assertNotNull(v.getGTable4());
		var dyn = new Bean1Family();
		dyn.setBean(new demo.ModuleGTable.Bean1());
		v.getGTable3().put(1, 2, dyn);

		var got = v.getGTable3().get(1, 2);
		assertNotNull(got, "生成factory路径put/get正常");
		assertNotNull(got.getBean(), "dynamic内层bean必须恢复");
		assertTrue(got.getBean() instanceof demo.ModuleGTable.Bean1, "实际bean类型必须正确");
	}

}
