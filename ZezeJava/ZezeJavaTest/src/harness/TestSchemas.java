package harness;

import Zeze.DynamicFixtures;
import Zeze.Metadata.DynamicRegistry;
import Zeze.TestComponentSchemas;

/** 同一测试进程的所有普通用例共享一份完整声明。独立链接测试由子 JVM 自行构建。 */
public final class TestSchemas {
	private TestSchemas() {
	}

	static {
		DynamicFixtures.demoSchemas()
				.modules(Game.App.moduleClasses())
				.modules(ClientGame.App.moduleClasses())
				.modules(Zezex.App.moduleClasses())
				.modules(TestComponentSchemas.ConcreteClientExtensionModule.class)
				.modules(java.util.List.of(new TestComponentSchemas.ManualClientModule()))
				.include(Zeze.Collections.TestDepartmentTreeDestroy.SCHEMA)
				.include(Zeze.Collections.TestDepartmentTreeManagerGuards.SCHEMA)
				.extend(new DynamicRegistry(TestComponentSchemas.SharedPayload.SCHEMA), demo.Module1.BSimple.SCHEMA)
				.extend(Zeze.Builtin.Game.Rank.RankPayload.REGISTRY,
						Zeze.Game.TestRankMergeSnapshotIndependent.CountedValue.SCHEMA)
				.extend(Zeze.Builtin.Online.AnyValue.REGISTRY, Zeze.Builtin.Online.BNotify.SCHEMA)
				.extend(Zeze.Builtin.Game.Online.OnlineUserData.REGISTRY, Zeze.Builtin.Game.Online.BNotify.SCHEMA)
				.build();
	}

	public static void initialize() {
	}
}
