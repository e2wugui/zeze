package Zeze;

import Zeze.Metadata.DynamicRegistry;
import Zeze.Metadata.Schema;
import Zeze.Metadata.SchemaAssembler;
import Zeze.Metadata.SchemaCompatibility;
import Zeze.Metadata.SchemaSnapshot;
import java.util.List;
import Zeze.Builtin.Timer.BNode;
import Zeze.Builtin.Timer.BOfflineRoleCustom;
import Zeze.Builtin.Timer.tNodes;
import Zeze.Transaction.DatabaseMemory;
import demo.Game.BTimerPayload;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestComponentSchemas {
	private static final String TIMER = "Zeze.Builtin.Timer.BTimer";
	private static final String PAYLOAD = "demo.Game.BTimerPayload";

	private static SchemaAssembler demoAssembler() {
		var assembler = new SchemaAssembler();
		assembler.registerExtensions(demo.Game.AbstractModule.SCHEMA.extensions());
		return assembler;
	}

	@Test
	public void removingLastTimerExtensionFailsBeforePublication() throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.takeoverPoolNext());
		conf.setDefaultTableConf(new Config.TableConf());
		var app = new Application("ComponentSchemas", conf);
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("component_schemas_" + conf.getServerId());
		app.getDatabases().put("", new DatabaseMemory(null, dbConf));
		var nodes = new tNodes();
		app.addTable("", nodes);
		try {
			app.registerExtensions(demo.Game.AbstractModule.SCHEMA.extensions());
			app.schemasCompatible();
			app.publishSchemas();

			// A fresh project with no extensions, in the same JVM as the old registry.
			app.setSchemas(new SchemaSnapshot());
			var failure = assertThrows(IllegalStateException.class, app::schemasCompatible);
			assertTrue(failure.getMessage().contains("Found Incompatible"), failure::getMessage);
			var current = app.getSchemas();
			var stored = app.getSchemasPrevious();
			assertNotNull(stored);
			for (var schema : List.of(stored, current)) {
				assertTrue(schema.tables.containsKey(nodes.getName()));
				assertTrue(schema.beans.containsKey("Zeze.Builtin.Timer.BNode"));
				var field = schema.beans.get(TIMER).getVariables().get(4);
				assertEquals(BOfflineRoleCustom.class.getName(), field.dynamicBeans.get(BOfflineRoleCustom.TYPEID));
			}
			assertEquals(PAYLOAD, stored.beans.get(TIMER).getVariables().get(4).dynamicBeans.get(BTimerPayload.TYPEID));
			assertNull(current.beans.get(TIMER).getVariables().get(4).dynamicBeans.get(BTimerPayload.TYPEID));
			assertFalse(current.beans.containsKey(PAYLOAD));

			app.registerExtensions(demo.Game.AbstractModule.SCHEMA.extensions());
			app.schemasCompatible();
		} finally {
			app.removeTable("", nodes);
		}
	}

	@Test
	public void onlyRegisteredTablesContributeTheirDependencies() {
		var builder = demoAssembler();
		assertTrue(builder.assemble(List.of()).beans.isEmpty());
		var nodes = new tNodes("_shard");
		var schemas = builder.assemble(List.of(nodes, new tNodes()));
		assertTrue(schemas.tables.containsKey(nodes.getName()));
		assertFalse(schemas.tables.containsKey("Zeze_Builtin_Timer_tIndexs"));
		assertFalse(schemas.tables.containsKey("Zeze_Builtin_Collections_Queue_tQueueNodes"));
		assertTrue(schemas.beans.containsKey(PAYLOAD));
		assertThrows(IllegalStateException.class, () -> schemas.addBean(new SchemaSnapshot.Bean(TIMER, false)));
		assertThrows(IllegalStateException.class, () ->
				schemas.addTable(new SchemaSnapshot.Table(nodes.getName(), "int", TIMER)));
	}

	@Test
	public void reassemblyKeepsManualDefinitionsAndIsolatesSnapshots() {
		var manual = playerSchema("int");
		manual.setAppVersion(7);
		var builder = new SchemaAssembler(manual);
		var nodes = new tNodes();
		var first = builder.assemble(List.of(nodes));
		assertTrue(first.tables.containsKey(nodes.getName()));
		var original = manual.beans.get("Player").getVariables().get(4);
		var field = first.beans.get("Player").getVariables().remove(4);
		field.dynamicBeans.clear();
		assertFalse(original.dynamicBeans.isEmpty());
		var next = builder.assemble(List.of());
		assertEquals(7, next.getAppVersion());
		assertEquals(manual.tables.keySet(), next.tables.keySet());
		assertEquals(manual.beans.keySet(), next.beans.keySet());
		assertNotSame(original, next.beans.get("Player").getVariables().get(4));
		assertTrue(first.tables.containsKey(nodes.getName()));
		manual.addTable(new SchemaSnapshot.Table(nodes.getName(), "long", "Player"));
		assertThrows(IllegalStateException.class, () -> builder.assemble(List.of(nodes)));
		assertTrue(first.beans.containsKey(TIMER));
	}

	@Test
	public void temporaryAbsenceRetainsHistoryAndLateOpenChecksBeforeRegistration() throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.takeoverPoolNext());
		conf.setDefaultTableConf(new Config.TableConf());
		var app = new Application("LateSchemas", conf);
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("late_schemas_" + conf.getServerId());
		app.getDatabases().put("", new DatabaseMemory(null, dbConf));
		var nodes = new tNodes("_late");
		app.addTable("", nodes);
		app.registerExtensions(demo.Game.AbstractModule.SCHEMA.extensions());
		app.schemasCompatible();
		app.publishSchemas();
		app.removeTable("", nodes);
		app.schemasCompatible();
		assertFalse(app.getSchemas().beans.containsKey(TIMER));
		app.publishSchemas();
		app.setSchemas(new SchemaSnapshot());
		var failure = assertThrows(IllegalStateException.class, () -> app.openDynamicTable("", nodes));
		assertTrue(failure.getMessage().contains("Found Incompatible"), failure::getMessage);
		assertNull(app.getTable(nodes.getName()));
		app.addTable("", nodes);
		try {
			assertThrows(IllegalStateException.class, app::schemasCompatible);
			assertTrue(app.getSchemasPrevious().beans.containsKey(PAYLOAD));
		} finally {
			app.removeTable("", nodes);
		}
	}

	public static final class DuplicateWireIds {
		public static final Schema.DynamicDef SCHEMA = Schema.dynamicBeanOnly("DuplicateWireIds")
				.candidate(1, BTimerPayload.class).candidate(2, BTimerPayload.class).build();
	}

	public static final class DuplicateOwner extends Zeze.Transaction.EmptyBean {
		public static final Schema.BeanDef SCHEMA = Schema.bean(DuplicateOwner.class, 1, DuplicateOwner::new)
				.field(1, "payload", DuplicateWireIds.class).build();
	}

	@Test
	public void assemblyAndRuntimeRejectTwoWireIdsForOneCandidate() {
		var registry = new DynamicRegistry(DuplicateWireIds.SCHEMA);
		assertThrows(IllegalStateException.class, () -> registry.create(1));
		assertThrows(IllegalStateException.class, () ->
				new SchemaAssembler().openTable(new SchemaSnapshot(), "duplicates", Schema.table("long", DuplicateOwner.class),
						pending -> fail("invalid table reached open")));
	}

	public static final class SharedPayload {
		public static final Schema.DynamicDef SCHEMA = Schema.dynamicBeanOnly("SharedPayload").extensible()
				.candidate(BTimerPayload.TYPEID, BTimerPayload.class).build();
	}

	public static final class SharedOwner extends Zeze.Transaction.EmptyBean {
		public static final Schema.BeanDef SCHEMA = Schema.bean(SharedOwner.class, 1, SharedOwner::new)
				.field(1, "payload", SharedPayload.class).list(2, "items", SharedPayload.class).build();
	}

	@Test
	public void sharedStaticCandidatesIsolateRuntimeExtensionsAndFieldMappings() throws Exception {
		var first = new DynamicRegistry(SharedPayload.SCHEMA);
		var second = new DynamicRegistry(SharedPayload.SCHEMA);
		first.register(demo.Module1.BSimple.SCHEMA);
		assertNotNull(first.create(demo.Module1.BSimple.TYPEID));
		assertNull(second.create(demo.Module1.BSimple.TYPEID));
		assertInstanceOf(BTimerPayload.class, second.create(BTimerPayload.TYPEID));

		var schemas = new SchemaSnapshot();
		new SchemaAssembler().openTable(schemas, "shared", Schema.table("long", SharedOwner.class), pending -> {});
		assertTrue(schemas.beans.containsKey(PAYLOAD));
		assertFalse(schemas.beans.containsKey(demo.Module1.BSimple.class.getName()));
		var fields = schemas.beans.get(SharedOwner.class.getName()).getVariables();
		var payload = fields.get(1).dynamicBeans;
		var items = fields.get(2).dynamicBeans;
		assertEquals(1, payload.size());
		assertEquals(payload, items);
		payload.clear();
		assertEquals(PAYLOAD, items.get(BTimerPayload.TYPEID));
		assertInstanceOf(BTimerPayload.class, first.create(BTimerPayload.TYPEID));
	}

	public static final class ConflictingNode extends Zeze.Transaction.EmptyBean {
		public static final Schema.BeanDef SCHEMA = Schema.bean(ConflictingNode.class, BNode.TYPEID,
				ConflictingNode::new).build();
	}

	public static final class RedefinedNode extends Zeze.Transaction.EmptyBean {
		public static final Schema.BeanDef SCHEMA = Schema.bean(BNode.class, BNode.TYPEID, BNode::new).build();
	}

	@Test
	public void lateTablesCheckTheDefinitionsOfTheirOwnAssembly() throws Exception {
		var builder = new SchemaAssembler();
		var current = builder.assemble(List.of(new tNodes()));
		var independent = builder.assemble(List.of());
		var conflict = Schema.table("long", ConflictingNode.class);
		var redefined = Schema.table("long", RedefinedNode.class);
		assertThrows(IllegalStateException.class, () -> builder.openTable(current, "collision", conflict,
				pending -> fail("typeId conflict reached open")));
		assertThrows(IllegalStateException.class, () -> builder.openTable(current, "redefined", redefined,
				pending -> fail("name conflict reached open")));
		assertEquals(1, current.tables.size());
		builder.openTable(current, "shard", tNodes.SCHEMA, pending -> assertTrue(pending.beans.containsKey(TIMER)));
		builder.openTable(independent, "collision", conflict, pending -> {});
		assertThrows(IllegalStateException.class, () -> builder.openTable(independent, "nodes", tNodes.SCHEMA,
				pending -> fail("late typeId conflict reached open")));
	}

	@Test
	public void lateTablesPreserveManualDefinitionsAndAllowIdenticalReopens() throws Exception {
		var manual = new SchemaSnapshot();
		manual.addBean(new SchemaSnapshot.Bean(PAYLOAD, false));
		var builder = new SchemaAssembler(manual);
		var current = builder.assemble(List.of());
		assertThrows(IllegalStateException.class, () -> builder.openTable(current, "manual",
				Schema.table("long", BTimerPayload.class), pending -> fail("manual conflict reached open")));
		builder.openTable(current, "shard", tNodes.SCHEMA, pending -> {});
		builder.openTable(current, "shard", tNodes.SCHEMA, pending -> {});
		assertThrows(IllegalStateException.class, () -> builder.openTable(current, "shard",
				Schema.table("int", BNode.class), pending -> fail("table conflict reached open")));
		assertEquals("long", current.tables.get("shard").keyName);
	}

	@Test
	public void failedPublicationDoesNotReserveDefinitions() throws Exception {
		var builder = new SchemaAssembler();
		var current = new SchemaSnapshot();
		assertThrows(IllegalStateException.class, () -> builder.openTable(current, "failed", tNodes.SCHEMA,
				pending -> { throw new IllegalStateException("publish failed"); }));
		builder.openTable(current, "replacement", Schema.table("long", ConflictingNode.class), pending -> {});
		assertEquals(java.util.Set.of("replacement"), current.tables.keySet());
	}

	@Test
	public void pendingTableIsInstalledOnlyAfterSuccessfulPublication() throws Exception {
		var schemas = new SchemaSnapshot();
		var builder = new SchemaAssembler();
		var name = "pending";
		var definition = Schema.table("long", BTimerPayload.class);
		assertThrows(IllegalStateException.class, () -> builder.openTable(schemas, name, definition, pending -> {
			assertTrue(pending.tables.containsKey(name));
			assertFalse(schemas.tables.containsKey(name));
			throw new IllegalStateException("publish failed");
		}));
		assertTrue(schemas.tables.isEmpty());
		assertTrue(schemas.beans.isEmpty());
		builder.openTable(schemas, name, definition, pending -> assertTrue(pending.beans.containsKey(PAYLOAD)));
		assertTrue(schemas.tables.containsKey(name));
		assertTrue(schemas.beans.containsKey(PAYLOAD));
	}

	@Test
	public void moduleDeclarationsReferToGeneratedDefinitions() {
		var module = demo.Game.AbstractModule.SCHEMA;
		assertTrue(module.extensions().stream().anyMatch(e ->
				e.target() == Zeze.Builtin.Timer.TimerCustomData.REGISTRY
						&& e.candidate() == BTimerPayload.SCHEMA));
	}

	@Test
	public void moduleBuilderSnapshotsTypedExtensions() {
		var builder = Schema.module();
		var empty = builder.build();
		var target = new DynamicRegistry(Schema.dynamicBeanOnly("test.moduleBuilder").extensible().build());
		var module = builder.extend(target, BTimerPayload.SCHEMA, BOfflineRoleCustom.SCHEMA).build();
		assertTrue(empty.extensions().isEmpty());
		assertEquals(List.of(new Schema.Extension(target, BTimerPayload.SCHEMA),
				new Schema.Extension(target, BOfflineRoleCustom.SCHEMA)), module.extensions());
		assertThrows(UnsupportedOperationException.class, () -> module.extensions().clear());
		assertThrows(IllegalArgumentException.class, () -> builder.extend(target));
	}

	@Test
	public void ordinaryAndExemptTablesUseTheSameAssemblyRules() {
		var checked = new demo.Module1.Table1();
		var ignored = new demo.Module1.Table5();
		var memory = new demo.Module1.tMemorySize();
		assertSame(demo.Module1.Table1.SCHEMA, Schema.tableDefOf(checked));
		assertNull(Schema.tableDefOf(ignored));
		assertNull(Schema.tableDefOf(memory));
		var schema = demoAssembler().assemble(List.of(checked, ignored, memory));
		assertEquals(java.util.Set.of(checked.getName()), schema.tables.keySet());
		assertFalse(schema.beans.containsKey(TIMER));
	}

	@Test
	public void parallelProjectsShareCodecsButPersistOnlyDeclaredExtensions() throws Exception {
		demoAssembler();
		try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
			var jobs = new java.util.ArrayList<java.util.concurrent.Future<?>>();
			for (int i = 0; i < 40; i++) {
				boolean demo = (i & 1) == 0;
				jobs.add(pool.submit(() -> {
					var builder = demo ? demoAssembler() : new SchemaAssembler();
					var project = builder.assemble(List.of(new tNodes(), new tNodes("_other")));
					assertEquals(demo, project.beans.containsKey(PAYLOAD));
					assertTrue(Zeze.Builtin.Timer.TimerCustomData.REGISTRY
							.create(BTimerPayload.TYPEID) != null);
					var first = project.beans.get(TIMER);
					var next = builder.assemble(List.of(new tNodes()));
					assertNotSame(first, next.beans.get(TIMER));
					assertEquals(2, project.tables.size());
					assertEquals(1, next.tables.size());
				}));
			}
			for (var job : jobs)
				job.get(20, java.util.concurrent.TimeUnit.SECONDS);
		}
	}

	private static SchemaSnapshot playerSchema(String payloadType) {
		var schemas = new SchemaSnapshot();
		schemas.addTable(new SchemaSnapshot.Table("players", "long", "Player"));
		var player = new SchemaSnapshot.Bean("Player", false);
		schemas.addBean(player);
		if (!payloadType.isEmpty()) {
			var field = new SchemaSnapshot.Variable();
			field.id = 4;
			field.name = "item";
			field.typeName = "dynamic";
			field.dynamicBeans.put(100, "Weapon");
			player.addVariable(field);
			var weapon = new SchemaSnapshot.Bean("Weapon", false);
			var damage = new SchemaSnapshot.Variable();
			damage.id = 1;
			damage.name = "damage";
			damage.typeName = payloadType;
			weapon.addVariable(damage);
			schemas.addBean(weapon);
		}
		return schemas;
	}

	@Test
	public void mergedSnapshotOwnsCurrentAndRetainedDefinitions() {
		var previous = playerSchema("int");
		previous.addTable(new SchemaSnapshot.Table("legacy", "long", "Weapon", 3));
		var current = playerSchema("");
		current.setAppVersion(7);
		current.tables.get("players").version = 2;
		var player = current.beans.get("Player");
		var field = new SchemaSnapshot.Variable();
		field.id = 5;
		field.name = "items";
		field.typeName = "map";
		field.keyName = "long";
		field.valueName = "dynamic";
		field.dynamicBeans.put(101, "Shield");
		current.addBean(new SchemaSnapshot.Bean("Shield", false));
		player.addVariable(field);

		var merged = SchemaCompatibility.check(previous, current, false).snapshot();
		var copy = SchemaCompatibility.check(null, merged, false).snapshot();
		assertEquals(7, copy.getAppVersion());
		assertEquals(2, copy.tables.get("players").version);
		assertEquals(3, copy.tables.get("legacy").version);
		var copiedPlayer = copy.beans.get("Player");
		var items = copiedPlayer.getVariables().get(5);
		assertEquals("items", items.name);
		assertEquals("map", items.typeName);
		assertEquals("long", items.keyName);
		assertEquals("dynamic", items.valueName);
		assertEquals("Shield", items.dynamicBeans.get(101));
		assertEquals("Weapon", copiedPlayer.getDeletedVars().get(4).dynamicBeans.get(100));

		copy.tables.get("players").version++;
		items.dynamicBeans.clear();
		copiedPlayer.getDeletedVars().get(4).dynamicBeans.clear();
		assertEquals(2, merged.tables.get("players").version);
		var mergedPlayer = merged.beans.get("Player");
		assertEquals("Shield", mergedPlayer.getVariables().get(5).dynamicBeans.get(101));
		assertEquals("Weapon", mergedPlayer.getDeletedVars().get(4).dynamicBeans.get(100));

		merged.tables.get("legacy").version++;
		merged.beans.get("Weapon").getVariables().get(1).typeName = "string";
		mergedPlayer.getVariables().get(5).dynamicBeans.clear();
		mergedPlayer.getDeletedVars().get(4).dynamicBeans.clear();
		assertEquals(3, previous.tables.get("legacy").version);
		assertEquals("int", previous.beans.get("Weapon").getVariables().get(1).typeName);
		assertEquals("Shield", field.dynamicBeans.get(101));
		assertEquals("Weapon", previous.beans.get("Player").getVariables().get(4).dynamicBeans.get(100));
	}

	@Test
	public void deletedDynamicFieldKeepsCandidateHistoryWithoutChangingInputs() {
		var first = playerSchema("int");
		var second = playerSchema("");
		var snapshot = SchemaCompatibility.check(first, second, true).snapshot();
		assertTrue(second.beans.get("Player").getDeletedVars().isEmpty());
		assertFalse(second.beans.containsKey("Weapon"));
		assertTrue(snapshot.beans.get("Player").getDeletedVars().containsKey(4));
		assertTrue(snapshot.beans.containsKey("Weapon"));
		var stored = new SchemaSnapshot();
		stored.decode(Zeze.Serialize.ByteBuffer.encode(snapshot));
		var third = playerSchema("int");
		SchemaCompatibility.check(stored, third, true);
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.check(stored, third, false));
		var broken = playerSchema("string");
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.check(stored, broken, true));
		assertTrue(broken.beans.get("Player").getDeletedVars().isEmpty());
		assertTrue(stored.beans.get("Player").getDeletedVars().containsKey(4));
	}

	@Test
	public void mergedDynamicHistoryIgnoresInsertionOrderButRejectsRemaps() {
		var previous = new SchemaSnapshot();
		var current = new SchemaSnapshot();
		current.addBean(new SchemaSnapshot.Bean("Merged", false));
		for (var name : List.of("First", "Second")) {
			var bean = new SchemaSnapshot.Bean(name, false);
			var field = new SchemaSnapshot.Variable();
			field.id = 1;
			field.name = "payload";
			field.typeName = "dynamic";
			// 1 和 6 在默认 LongHashMap 中冲突，逆序插入会改变迭代顺序。
			if (name.equals("First")) {
				field.dynamicBeans.put(1, "A");
				field.dynamicBeans.put(6, "B");
			} else {
				field.dynamicBeans.put(6, "B");
				field.dynamicBeans.put(1, "A");
			}
			bean.addVariable(field);
			previous.addBean(bean);
			previous.addTable(new SchemaSnapshot.Table(name, "long", name));
			current.addTable(new SchemaSnapshot.Table(name, "long", "Merged"));
		}
		SchemaCompatibility.precheck(previous, current, false);
		var snapshot = SchemaCompatibility.check(previous, current, false).snapshot();
		var candidates = snapshot.beans.get("Merged").getDeletedVars().get(1).dynamicBeans;
		assertEquals("A", candidates.get(1));
		assertEquals("B", candidates.get(6));
		previous.beans.get("Second").getVariables().get(1).dynamicBeans.put(6, "C");
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.precheck(previous, current, false));
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.check(previous, current, false));
	}

	@Test
	public void additionsAreCompatibleButWireRemapsAndNestedChangesAreNot() throws Exception {
		var base = new SchemaAssembler().assemble(List.of(new tNodes()));
		var extended = demoAssembler().assemble(List.of(new tNodes()));
		SchemaCompatibility.check(base, extended, false);
		var snapshot = Zeze.Serialize.ByteBuffer.encode(extended);
		var stored = new SchemaSnapshot();
		stored.decode(snapshot);
		SchemaCompatibility.check(stored, extended, false);
		var candidates = stored.beans.get(TIMER).getVariables().get(4).dynamicBeans;
		candidates.put(BTimerPayload.TYPEID, "old.Payload");
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.check(stored, extended, false));
		candidates.put(BTimerPayload.TYPEID, PAYLOAD);
		var field = stored.beans.get(PAYLOAD).getVariables().get(1);
		field.typeName = "string";
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.check(stored, extended, false));
	}

	@Test
	public void handWrittenApplicationChecksGeneratedTablesAndPublishesLateTemplates() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.takeoverPoolNext());
		conf.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("late_template_" + conf.getServerId());
		conf.getDatabaseConfMap().put("", db);
		var app = new Application("LateTemplate", conf);
		var template = new tNodes("_template");
		app.addTable("", template);
		try {
			app.start();
			assertTrue(app.getSchemas().beans.containsKey(TIMER));
			var table = new Zeze.Transaction.TableDynamic<>(app, "LateNodes", template);
			assertSame(template, table.getTemplate());
			assertSame(tNodes.SCHEMA, Schema.tableDefOf(table));
			var nested = new Zeze.Transaction.TableDynamic<>(app, "NestedNodes", table);
			assertSame(table, nested.getTemplate());
			assertSame(tNodes.SCHEMA, Schema.tableDefOf(nested));
			assertTrue(app.getSchemas().tables.containsKey(nested.getName()));
			assertTrue(app.getSchemas().tables.containsKey(table.getName()));
			var key = Zeze.Serialize.ByteBuffer.Allocate();
			key.WriteString("zeze.Schemas.V4." + conf.getServerId());
			var snapshot = new SchemaSnapshot();
			snapshot.decode(app.getDatabase("").requireDirectOperates().getDataWithVersion(key).data);
			assertTrue(snapshot.tables.containsKey(template.getName()));
			assertTrue(snapshot.tables.containsKey(table.getName()));
			assertTrue(snapshot.tables.containsKey(nested.getName()));
		} finally {
			app.stop();
		}
	}

	public static abstract class AbstractExtensionModule implements IModule {
		public static final Schema.ModuleDef SCHEMA = Schema.module()
				.extend(Zeze.Builtin.Timer.TimerCustomData.REGISTRY, BTimerPayload.SCHEMA)
				.build();

		@Override public String getFullName() { return "test.Ext"; }
		@Override public String getName() { return "Ext"; }
		@Override public int getId() { return 9999; }
	}

	public static class ConcreteExtensionModule extends AbstractExtensionModule {
		public ConcreteExtensionModule(AppBase app) {
			// 构造期间扩展应已注册，可直接校验动态编解码。
			assertNotNull(Zeze.Builtin.Timer.TimerCustomData.REGISTRY.create(BTimerPayload.TYPEID));
		}
	}

	public static final DynamicRegistry CLIENT_ONLY_REGISTRY =
			new DynamicRegistry(Schema.dynamicBeanOnly("test.clientOnly").extensible().build());

	public static abstract class AbstractClientExtensionModule implements IModule {
		public static final Schema.ModuleDef SCHEMA = Schema.module()
				.extend(CLIENT_ONLY_REGISTRY, BTimerPayload.SCHEMA)
				.build();

		@Override public String getFullName() { return "test.ClientExt"; }
		@Override public String getName() { return "ClientExt"; }
		@Override public int getId() { return 9998; }
	}

	public static class ConcreteClientExtensionModule extends AbstractClientExtensionModule {
		public ConcreteClientExtensionModule(AppBase app) {
			assertNotNull(CLIENT_ONLY_REGISTRY.create(BTimerPayload.TYPEID));
		}
	}

	@Test
	public void appBaseCreateModulesRegistersRuntimeExtensionsWithoutZeze() {
		var appBase = new AppBase() {
			@Override
			public @org.jspecify.annotations.Nullable Application getZeze() {
				return null;
			}
		};
		var created = appBase.createModules(new Class<?>[]{ConcreteClientExtensionModule.class});
		assertEquals(1, created.length);
		assertInstanceOf(ConcreteClientExtensionModule.class, created[0]);
		assertInstanceOf(BTimerPayload.class, CLIENT_ONLY_REGISTRY.create(BTimerPayload.TYPEID));
	}

	@Test
	public void mapAndSortedMapAreCompatibleInBothDirections() {
		var asMap = new SchemaSnapshot();
		var mapBean = new SchemaSnapshot.Bean("Container", false);
		var mapVar = new SchemaSnapshot.Variable();
		mapVar.id = 1;
		mapVar.name = "entries";
		mapVar.typeName = "map";
		mapVar.keyName = "long";
		mapVar.valueName = "string";
		mapBean.addVariable(mapVar);
		asMap.addBean(mapBean);
		asMap.addTable(new SchemaSnapshot.Table("t_container", "long", "Container"));

		var asSorted = new SchemaSnapshot();
		var sortedBean = new SchemaSnapshot.Bean("Container", false);
		var sortedVar = new SchemaSnapshot.Variable();
		sortedVar.id = 1;
		sortedVar.name = "entries";
		sortedVar.typeName = "sortedmap";
		sortedVar.keyName = "long";
		sortedVar.valueName = "string";
		sortedBean.addVariable(sortedVar);
		asSorted.addBean(sortedBean);
		asSorted.addTable(new SchemaSnapshot.Table("t_container", "long", "Container"));

		assertDoesNotThrow(() -> SchemaCompatibility.check(asMap, asSorted, false));
		assertDoesNotThrow(() -> SchemaCompatibility.check(asSorted, asMap, false));
	}

	@Test
	public void appBaseCreateModulesRegistersStaticModuleExtensions() throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.takeoverPoolNext());
		conf.setDefaultTableConf(new Config.TableConf());
		var app = new Application("CreateModulesSchema", conf);
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("create_modules_schema_" + conf.getServerId());
		app.getDatabases().put("", new DatabaseMemory(null, dbConf));
		var nodes = new tNodes();
		app.addTable("", nodes);
		var appBase = new AppBase() {
			@Override
			public Application getZeze() {
				return app;
			}
		};
		try {
			var created = appBase.createModules(new Class<?>[]{ConcreteExtensionModule.class});
			assertEquals(1, created.length);
			assertInstanceOf(ConcreteExtensionModule.class, created[0]);
			app.schemasCompatible();
			assertTrue(app.getSchemas().beans.containsKey(PAYLOAD));
			assertEquals(PAYLOAD, app.getSchemas().beans.get(TIMER).getVariables().get(4).dynamicBeans.get(BTimerPayload.TYPEID));
		} finally {
			app.removeTable("", nodes);
		}
	}
}
