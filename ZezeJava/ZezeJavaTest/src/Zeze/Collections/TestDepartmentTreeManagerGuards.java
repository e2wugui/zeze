package Zeze.Collections;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import harness.FastServerIds;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Collections.DepartmentTree;
import Zeze.Collections.LinkedMap;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Util.FuncLong;
import Zeze.Util.OutLong;
import Zeze.Util.TaskSpec;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND2-C0-3回归：getOrAddManager/deleteManager对部门行缺失的防护。
 * c97e4c566修了create/delete/moveDepartment的同族场景，但管理员增删入口仍是裸NPE：
 * 现约定getOrAddManager抛带语义IllegalArgumentException（与getDepartmentMembers的
 * not found处理对齐），deleteManager按"没有这个管理员"返回null（删除幂等）。
 */
@Fast
public class TestDepartmentTreeManagerGuards {


	// 与TestQueueCompatible的500+、TestDelayRemoveOnTimer的600+、TestLinkedMapBrokenData的700+错开。
	private static final AtomicInteger NextServerId = new AtomicInteger(FastServerIds.TEST_DEPARTMENT_TREE_MANAGER_GUARDS);

	// 最小Bean：仅需encode/decode（typeId默认按类名hash）。
	public static class Manager extends Bean {
		public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.DynamicFixtures.bean(Manager.class, Manager::new);

		@Override
		public void encode(ByteBuffer bb) {
		}

		@Override
		public void decode(IByteBuffer bb) {
		}
	}

	public static class Member extends Bean {
		public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.DynamicFixtures.bean(Member.class, Member::new);

		@Override
		public void encode(ByteBuffer bb) {
		}

		@Override
		public void decode(IByteBuffer bb) {
		}
	}

	public static class DepartmentMember extends Bean {
		public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.DynamicFixtures.bean(DepartmentMember.class, DepartmentMember::new);

		@Override
		public void encode(ByteBuffer bb) {
		}

		@Override
		public void decode(IByteBuffer bb) {
		}
	}

	public static class GroupData extends Bean {
		public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.DynamicFixtures.bean(GroupData.class, GroupData::new);

		@Override
		public void encode(ByteBuffer bb) {
		}

		@Override
		public void decode(IByteBuffer bb) {
		}
	}

	public static class DepartmentData extends Bean {
		public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.DynamicFixtures.bean(DepartmentData.class, DepartmentData::new);

		@Override
		public void encode(ByteBuffer bb) {
		}

		@Override
		public void decode(IByteBuffer bb) {
		}
	}

	private static final long MissingDepartmentId = 999_999;

	private DepartmentTree.@Nullable Module departmentTreeModule;

	private Application newApp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(NextServerId.getAndIncrement());
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("dept_tree_manager_test_" + conf.getServerId());
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		var app = new Application("TestDepartmentTreeManagerGuards" + conf.getServerId(), conf);
		// 模块必须在start之前注册（demo.App同序）
		var linkedMapModule = new LinkedMap.Module(app);
		departmentTreeModule = new DepartmentTree.Module(app, linkedMapModule);
		return app;
	}

	private static void run(Application app, String name, FuncLong action) {
		var rc = TaskSpec.ofProcedure(app.newProcedure(action, name)).call();
		Assertions.assertEquals(0L, rc);
	}

	@Test
	public void test1_ManagerGuardsOnMissingDepartment() throws Exception {
		var app = newApp();
		try {
			app.start();
			var tree = requireNonNull(departmentTreeModule).open("guards1",
					Manager.class, Member.class, DepartmentMember.class, GroupData.class, DepartmentData.class);
			run(app, "create", () -> {
				tree.create();
				return 0L;
			});

			// getOrAddManager(不存在部门)：抛带语义IAE而非裸NPE
			run(app, "getOrAddManager.missing", () -> {
				var ex = Assertions.assertThrows(IllegalArgumentException.class,
						() -> tree.getOrAddManager(MissingDepartmentId, "acc1"));
				Assertions.assertTrue(ex.getMessage().contains(Long.toString(MissingDepartmentId)));
				return 0L;
			});

			// deleteManager(不存在部门)：返回null（删除幂等，不抛）
			run(app, "deleteManager.missing", () -> {
				Assertions.assertNull(tree.deleteManager(MissingDepartmentId, "acc1"),
						"deleteManager对缺失部门必须返回null而非NPE");
				return 0L;
			});

			// 正常路径回归：真实部门上增删管理员不受影响
			var out = new OutLong();
			run(app, "createDepartment", () -> tree.createDepartment(0, "d1", 100, out));
			var departmentId = out.value;
			run(app, "getOrAddManager.ok", () -> {
				var manager = requireNonNull(tree.getOrAddManager(departmentId, "acc1"));
				Assertions.assertSame(manager, tree.getOrAddManager(departmentId, "acc1"));
				return 0L;
			});
			run(app, "deleteManager.ok", () -> {
				var m = tree.deleteManager(departmentId, "acc1");
				Assertions.assertNotNull(m, "已添加的管理员必须能删除");
				Assertions.assertNull(tree.deleteManager(departmentId, "acc1"), "重复删除返回null");
				return 0L;
			});
		} finally {
			app.stop();
		}
	}

	public static final Zeze.Metadata.Schema.ModuleDef SCHEMA = Zeze.Metadata.Schema.module()
			.extend(Zeze.Builtin.Collections.DepartmentTree.DepartmentValue.REGISTRY,
					Manager.SCHEMA, GroupData.SCHEMA, DepartmentData.SCHEMA)
			.extend(Zeze.Builtin.Collections.LinkedMap.LinkedMapValue.REGISTRY,
					Member.SCHEMA, DepartmentMember.SCHEMA)
			.build();
}
