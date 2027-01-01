package Zeze;

import Zeze.Metadata.DynamicRegistry;
import Zeze.Metadata.Schema;
import Zeze.Metadata.SchemaAssembler;
import Zeze.Metadata.SchemaCompatibility;
import Zeze.Metadata.SchemaSnapshot;
import Zeze.Metadata.SchemaCodecV4;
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

	@Test
	public void restartedApplicationUsesTheSameTimerCandidates() throws Exception {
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
		app.assembleAndPrecheckSchema();
		app.publishSchema();
		app.removeTable("", nodes);

		var restart = new Application("ComponentSchemas", conf);
		restart.getDatabases().put("", app.getDatabase(""));
		restart.addTable("", nodes);
		try {
			restart.assembleAndPrecheckSchema();
			var current = restart.getSchemaSnapshot();
			var stored = restart.getStoredSchema();
			assertNotNull(stored);
			for (var schema : List.of(stored, current)) {
				assertTrue(schema.tables().containsKey(nodes.getName()));
				assertTrue(schema.beans().containsKey("Zeze.Builtin.Timer.BNode"));
				var field = schema.beans().get(TIMER).fields().get(4);
				assertEquals(BOfflineRoleCustom.class.getName(), field.dynamicBeans().get(BOfflineRoleCustom.TYPEID));
			}
			assertEquals(PAYLOAD, stored.beans().get(TIMER).fields().get(4).dynamicBeans().get(BTimerPayload.TYPEID));
			assertEquals(stored.beans().get(TIMER), current.beans().get(TIMER));
			assertTrue(current.beans().containsKey(PAYLOAD));
		} finally {
			restart.removeTable("", nodes);
		}
	}

	@Test
	public void onlyRegisteredTablesContributeTheirDependencies() {
		var builder = new SchemaAssembler();
		assertTrue(builder.assemble(List.of()).beans().isEmpty());
		var nodes = new tNodes("_shard");
		var schemas = builder.assemble(List.of(nodes, new tNodes()));
		assertTrue(schemas.tables().containsKey(nodes.getName()));
		assertFalse(schemas.tables().containsKey("Zeze_Builtin_Timer_tIndexs"));
		assertFalse(schemas.tables().containsKey("Zeze_Builtin_Collections_Queue_tQueueNodes"));
		assertTrue(schemas.beans().containsKey(PAYLOAD));
		assertFalse(schemas.beans().containsKey(demo.Bean1.class.getName()));
		assertEquals(Zeze.Builtin.SafeBatch.BBatch.class.getName(),
				schemas.beans().get(TIMER).fields().get(4).dynamicBeans().get(Zeze.Builtin.SafeBatch.BBatch.TYPEID));
		assertThrows(IllegalStateException.class, () -> schemas.toBuilder().addBean(new SchemaSnapshot.Bean(TIMER, false)));
		assertThrows(IllegalStateException.class, () ->
				schemas.toBuilder().addTable(new SchemaSnapshot.Table(nodes.getName(), "int", TIMER)));
	}

	@Test
	public void reassemblyKeepsManualDefinitionsAndIsolatesSnapshots() {
		var manual = playerSchema("int").toBuilder().appVersion(7).build();
		var builder = new SchemaAssembler(manual);
		var nodes = new tNodes();
		var first = builder.assemble(List.of(nodes));
		assertTrue(first.tables().containsKey(nodes.getName()));
		var original = manual.beans().get("Player").fields().get(4);
		assertThrows(UnsupportedOperationException.class, () -> first.beans().get("Player").fields().remove(4));
		assertThrows(UnsupportedOperationException.class, original.dynamicBeans()::clear);
		assertFalse(original.dynamicBeans().isEmpty());
		var next = builder.assemble(List.of());
		assertEquals(7, next.appVersion());
		assertEquals(manual.tables().keySet(), next.tables().keySet());
		assertEquals(manual.beans().keySet(), next.beans().keySet());
		assertSame(original, next.beans().get("Player").fields().get(4));
		assertTrue(first.tables().containsKey(nodes.getName()));
		var conflict = manual.toBuilder().addTable(new SchemaSnapshot.Table(nodes.getName(), "long", "Player")).build();
		assertThrows(IllegalStateException.class, () -> new SchemaAssembler(conflict).assemble(List.of(nodes)));
		assertTrue(first.beans().containsKey(TIMER));
	}

	@Test
	public void firstStartupWithoutDeclarationsSkipsMetadataUntilATableIsRegistered() throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.takeoverPoolNext());
		conf.setDefaultTableConf(new Config.TableConf());
		var app = new Application("OptionalSchemas", conf);
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("optional_schemas_" + conf.getServerId());
		var db = new DatabaseMemory(null, dbConf);
		app.getDatabases().put("", db);
		var key = Zeze.Serialize.ByteBuffer.encodeString("zeze.Schemas.V4." + conf.getServerId());
		app.assembleAndPrecheckSchema();
		app.publishSchema();
		assertNull(app.getSchemaSnapshot());
		assertNull(db.requireDirectOperates().getDataWithVersion(key));

		var nodes = new tNodes("_optional");
		app.addTable("", nodes);
		try {
			app.assembleAndPrecheckSchema();
			app.publishSchema();
		} finally {
			app.removeTable("", nodes);
		}
		app.assembleAndPrecheckSchema();
		assertTrue(app.getSchemaSnapshot().tables().isEmpty());
		assertTrue(app.getStoredSchema().tables().containsKey(nodes.getName()));
	}

	@Test
	public void explicitEmptyManualSchemaStillPublishes() throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.takeoverPoolNext());
		conf.setDefaultTableConf(new Config.TableConf());
		var app = new Application("EmptyExtensions", conf);
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("empty_extensions_" + conf.getServerId());
		var db = new DatabaseMemory(null, dbConf);
		app.getDatabases().put("", db);
		app.setSchemas(new SchemaSnapshot.Builder().build());
		app.assembleAndPrecheckSchema();
		app.publishSchema();
		var key = Zeze.Serialize.ByteBuffer.encodeString("zeze.Schemas.V4." + conf.getServerId());
		var stored = db.requireDirectOperates().getDataWithVersion(key);
		assertNotNull(stored);
		assertEquals(new SchemaSnapshot.Builder().appVersion(conf.getAppVersion()).build(), SchemaCodecV4.decode(stored.data));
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
		// 模拟旧版本的候选结构。表暂时缺席后，重新开表仍须检查这份历史。
		var old = new SchemaAssembler().assemble(List.of(nodes));
		var beans = new java.util.HashMap<>(old.beans());
		beans.put(PAYLOAD, new SchemaSnapshot.Bean(PAYLOAD, false, new SchemaSnapshot.Field(1, "TargetId", "string")));
		app.setSchemas(new SchemaSnapshot(old.appVersion(), old.tables(), beans));
		app.assembleAndPrecheckSchema();
		app.publishSchema();
		app.setSchemas(new SchemaSnapshot.Builder().build());
		app.assembleAndPrecheckSchema();
		assertFalse(app.getSchemaSnapshot().beans().containsKey(TIMER));
		app.publishSchema();
		var restart = new Application("LateSchemas", conf);
		restart.getDatabases().put("", app.getDatabase(""));
		var failure = assertThrows(IllegalStateException.class, () -> restart.openDynamicTable("", nodes));
		assertTrue(failure.getMessage().contains("Found Incompatible"), failure::getMessage);
		assertNull(restart.getTable(nodes.getName()));
		assertNull(restart.getSchemaSnapshot());
		assertNull(restart.getStoredSchema());
		restart.addTable("", nodes);
		try {
			assertThrows(IllegalStateException.class, restart::assembleAndPrecheckSchema);
			assertTrue(restart.getStoredSchema().beans().containsKey(PAYLOAD));
		} finally {
			restart.removeTable("", nodes);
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
				new SchemaAssembler().assembleRuntime(List.of(), 0).openTable("duplicates", Schema.table("long", DuplicateOwner.class),
						pending -> fail("invalid table reached open")));
	}

	public static final class SharedPayload {
		public static final Schema.DynamicDef SCHEMA = Schema.dynamicBeanOnly("SharedPayload").extensible()
				.candidate(BTimerPayload.TYPEID, BTimerPayload.class).build();
	}

	public static final class SharedOwner extends Zeze.Transaction.EmptyBean {
		public static final Schema.BeanDef SCHEMA = Schema.bean(SharedOwner.class, 1, SharedOwner::new)
				.field(1, "payload", SharedPayload.class).list(2, "items", SharedPayload.class)
				.gtable(3, "grid", "long", "string", SharedPayload.class).build();
	}

	@Test
	public void registriesAndFieldsShareLinkedCandidates() throws Exception {
		var first = new DynamicRegistry(SharedPayload.SCHEMA);
		var second = new DynamicRegistry(SharedPayload.SCHEMA);
		assertNotNull(first.create(demo.Module1.BSimple.TYPEID));
		assertNotNull(second.create(demo.Module1.BSimple.TYPEID));
		assertInstanceOf(BTimerPayload.class, second.create(BTimerPayload.TYPEID));

		var assembly = new SchemaAssembler().assembleRuntime(List.of(), 0);
		assembly.openTable("shared", Schema.table("long", SharedOwner.class), pending -> {});
		var schemas = assembly.snapshot();
		assertTrue(schemas.beans().containsKey(PAYLOAD));
		assertTrue(schemas.beans().containsKey(demo.Module1.BSimple.class.getName()));
		var fields = schemas.beans().get(SharedOwner.class.getName()).fields();
		var payload = fields.get(1).dynamicBeans();
		var items = fields.get(2).dynamicBeans();
		assertEquals(2, payload.size());
		assertSame(payload, items);
		assertEquals(new SchemaSnapshot.Field(3, "grid", "gtable", "long,string", "dynamic", payload),
				fields.get(3));
		assertThrows(IllegalStateException.class, () -> Schema.bean(SharedOwner.class, 1, SharedOwner::new)
				.field(1, "a", "int").field(1, "b", "long").build());
		assertThrows(UnsupportedOperationException.class, payload::clear);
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
		var current = builder.assembleRuntime(List.of(new tNodes()), 0);
		var independent = builder.assembleRuntime(List.of(), 0);
		var conflict = Schema.table("long", ConflictingNode.class);
		var redefined = Schema.table("long", RedefinedNode.class);
		assertThrows(IllegalStateException.class, () -> current.openTable("collision", conflict,
				pending -> fail("typeId conflict reached open")));
		assertThrows(IllegalStateException.class, () -> current.openTable("redefined", redefined,
				pending -> fail("name conflict reached open")));
		assertEquals(1, current.snapshot().tables().size());
		current.openTable("shard", tNodes.SCHEMA, pending -> assertTrue(pending.beans().containsKey(TIMER)));
		independent.openTable("collision", conflict, pending -> {});
		assertThrows(IllegalStateException.class, () -> independent.openTable("nodes", tNodes.SCHEMA,
				pending -> fail("late typeId conflict reached open")));
	}

	@Test
	public void lateTablesPreserveManualDefinitionsAndAllowIdenticalReopens() throws Exception {
		var manual = new SchemaSnapshot.Builder();
		manual.addBean(new SchemaSnapshot.Bean(demo.Bean1.class.getName(), false));
		var builder = new SchemaAssembler(manual.build());
		var current = builder.assembleRuntime(List.of(), 0);
		assertThrows(IllegalStateException.class, () -> current.openTable("manual",
				Schema.table("long", demo.Bean1.class), pending -> fail("manual conflict reached open")));
		current.openTable("shard", tNodes.SCHEMA, pending -> {});
		current.openTable("shard", tNodes.SCHEMA, pending -> {});
		assertThrows(IllegalStateException.class, () -> current.openTable("shard",
				Schema.table("int", BNode.class), pending -> fail("table conflict reached open")));
		assertEquals("long", current.snapshot().tables().get("shard").keyName());
	}

	@Test
	public void failedPublicationDoesNotReserveDefinitions() throws Exception {
		var builder = new SchemaAssembler();
		var current = builder.assembleRuntime(List.of(), 0);
		assertThrows(IllegalStateException.class, () -> current.openTable("failed", tNodes.SCHEMA,
				pending -> { throw new IllegalStateException("publish failed"); }));
		current.openTable("replacement", Schema.table("long", ConflictingNode.class), pending -> {});
		assertEquals(java.util.Set.of("replacement"), current.snapshot().tables().keySet());
	}

	@Test
	public void pendingTableIsInstalledOnlyAfterSuccessfulPublication() throws Exception {
		var schemas = new SchemaAssembler().assembleRuntime(List.of(), 42);
		var before = schemas.snapshot();
		var name = "pending";
		var definition = Schema.table("long", BTimerPayload.class);
		assertThrows(IllegalStateException.class, () -> schemas.openTable(name, definition, pending -> {
			assertTrue(pending.tables().containsKey(name));
			assertFalse(schemas.snapshot().tables().containsKey(name));
			throw new IllegalStateException("publish failed");
		}));
		assertSame(before, schemas.snapshot());
		assertTrue(schemas.snapshot().tables().isEmpty());
		assertTrue(schemas.snapshot().beans().isEmpty());
		schemas.openTable(name, definition, pending -> assertTrue(pending.beans().containsKey(PAYLOAD)));
		assertFalse(before.tables().containsKey(name));
		assertNotSame(before, schemas.snapshot());
		assertEquals(42, schemas.snapshot().appVersion());
		assertTrue(schemas.snapshot().tables().containsKey(name));
		assertTrue(schemas.snapshot().beans().containsKey(PAYLOAD));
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
		assertNull(target.create(BTimerPayload.TYPEID));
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
		var schema = new SchemaAssembler().assemble(List.of(checked, ignored, memory));
		assertEquals(java.util.Set.of(checked.getName()), schema.tables().keySet());
		assertFalse(schema.beans().containsKey(TIMER));
	}

	@Test
	public void parallelProjectsPersistTheSameCandidates() throws Exception {
		try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
			var jobs = new java.util.ArrayList<java.util.concurrent.Future<?>>();
			for (int i = 0; i < 40; i++) {
				jobs.add(pool.submit(() -> {
					var builder = new SchemaAssembler();
					var project = builder.assemble(List.of(new tNodes(), new tNodes("_other")));
					assertTrue(project.beans().containsKey(PAYLOAD));
					assertTrue(Zeze.Builtin.Timer.TimerCustomData.REGISTRY
							.create(BTimerPayload.TYPEID) != null);
					var first = project.beans().get(TIMER);
					var next = builder.assemble(List.of(new tNodes()));
					assertNotSame(first, next.beans().get(TIMER));
					assertEquals(2, project.tables().size());
					assertEquals(1, next.tables().size());
				}));
			}
			for (var job : jobs)
				job.get(20, java.util.concurrent.TimeUnit.SECONDS);
		}
	}

	private static SchemaSnapshot playerSchema(String payloadType) {
		var schemas = new SchemaSnapshot.Builder().addTable(new SchemaSnapshot.Table("players", "long", "Player"));
		if (payloadType.isEmpty())
			schemas.addBean(new SchemaSnapshot.Bean("Player", false));
		else {
			var field = new SchemaSnapshot.Field(4, "item", "dynamic", "", "", java.util.Map.of(100L, "Weapon"));
			schemas.addBean(new SchemaSnapshot.Bean("Player", false, field));
			schemas.addBean(new SchemaSnapshot.Bean("Weapon", false, new SchemaSnapshot.Field(1, "damage", payloadType)));
		}
		return schemas.build();
	}

	@Test
	public void mergedSnapshotSharesOnlyImmutableDefinitions() {
		var previous = playerSchema("int").toBuilder()
				.addTable(new SchemaSnapshot.Table("legacy", "long", "Weapon", 3)).build();
		var candidates = new java.util.HashMap<Long, String>();
		candidates.put(101L, "Shield");
		var field = new SchemaSnapshot.Field(5, "items", "map", "long", "dynamic", candidates);
		candidates.clear();
		var current = new SchemaSnapshot.Builder().appVersion(7)
				.addTable(new SchemaSnapshot.Table("players", "long", "Player", 2))
				.addBean(new SchemaSnapshot.Bean("Shield", false))
				.addBean(new SchemaSnapshot.Bean("Player", false, field)).build();

		var merged = SchemaCompatibility.checkAndMerge(previous, current, false).snapshot();
		var copy = SchemaCompatibility.checkAndMerge(null, merged, false).snapshot();
		assertEquals(7, copy.appVersion());
		assertEquals(2, copy.tables().get("players").version());
		assertEquals(3, copy.tables().get("legacy").version());
		var copiedPlayer = copy.beans().get("Player");
		var items = copiedPlayer.fields().get(5);
		assertEquals("items", items.name());
		assertEquals("map", items.typeName());
		assertEquals("long", items.keyName());
		assertEquals("dynamic", items.valueName());
		assertEquals("Shield", items.dynamicBeans().get(101L));
		assertEquals("Weapon", copiedPlayer.deletedFields().get(4).dynamicBeans().get(100L));

		assertSame(previous.tables().get("legacy"), merged.tables().get("legacy"));
		assertSame(previous.beans().get("Weapon"), merged.beans().get("Weapon"));
		assertSame(current.beans().get("Shield"), merged.beans().get("Shield"));
		assertSame(field, items);
		assertThrows(UnsupportedOperationException.class, items.dynamicBeans()::clear);
		assertThrows(UnsupportedOperationException.class, copiedPlayer.deletedFields()::clear);
		assertThrows(UnsupportedOperationException.class, merged.tables()::clear);
		assertThrows(UnsupportedOperationException.class, merged.beans()::clear);
	}

	@Test
	public void deletedDynamicFieldKeepsCandidateHistoryWithoutChangingInputs() {
		var first = playerSchema("int");
		var second = playerSchema("");
		var snapshot = SchemaCompatibility.checkAndMerge(first, second, true).snapshot();
		assertTrue(second.beans().get("Player").deletedFields().isEmpty());
		assertFalse(second.beans().containsKey("Weapon"));
		assertTrue(snapshot.beans().get("Player").deletedFields().containsKey(4));
		assertTrue(snapshot.beans().containsKey("Weapon"));
		var stored = SchemaCodecV4.decode(SchemaCodecV4.encode(snapshot));
		var third = playerSchema("int");
		SchemaCompatibility.checkAndMerge(stored, third, true);
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.checkAndMerge(stored, third, false));
		var broken = playerSchema("string");
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.checkAndMerge(stored, broken, true));
		assertTrue(broken.beans().get("Player").deletedFields().isEmpty());
		assertTrue(stored.beans().get("Player").deletedFields().containsKey(4));
	}

	@Test
	public void absentTableAndDeletedFieldRetainTheirSharedDependencies() {
		var absent = new SchemaSnapshot.Table("absent", "long", "Root");
		var active = new SchemaSnapshot.Table("active", "long", "Owner");
		var removed = new SchemaSnapshot.Field(1, "payload", "Payload");
		var previous = new SchemaSnapshot.Builder().addTable(absent).addTable(active)
				.addBean(new SchemaSnapshot.Bean("Root", false, new SchemaSnapshot.Field(1, "next", "Shared")))
				.addBean(new SchemaSnapshot.Bean("Shared", false, new SchemaSnapshot.Field(1, "back", "Root")))
				.addBean(new SchemaSnapshot.Bean("Owner", false, removed))
				.addBean(new SchemaSnapshot.Bean("Payload", false, new SchemaSnapshot.Field(1, "ref", "Shared")))
				.addBean(new SchemaSnapshot.Bean("Unused", false)).build();
		var current = new SchemaSnapshot.Builder().addTable(active)
				.addBean(new SchemaSnapshot.Bean("Owner", false)).build();

		SchemaCompatibility.precheck(previous, current, false);
		var merged = SchemaCompatibility.checkAndMerge(previous, current, false).snapshot();
		assertEquals(previous.tables(), merged.tables());
		assertEquals(java.util.Set.of("Owner", "Payload", "Root", "Shared"), merged.beans().keySet());
		assertEquals(removed, merged.beans().get("Owner").deletedFields().get(1));
		assertFalse(SchemaCompatibility.checkAndMerge(merged, current, false).changed());
	}

	@Test
	public void mergedDynamicHistoryIgnoresInsertionOrderButRejectsRemaps() {
		var current = new SchemaSnapshot.Builder().addBean(new SchemaSnapshot.Bean("Merged", false));
		var previous = new SchemaSnapshot.Builder();
		for (var name : List.of("First", "Second")) {
			var candidates = new java.util.LinkedHashMap<Long, String>();
			candidates.put(1L, "A");
			candidates.put(6L, "B");
			var field = new SchemaSnapshot.Field(1, "payload", "dynamic", "", "",
					name.equals("First") ? candidates : candidates.reversed());
			previous.addBean(new SchemaSnapshot.Bean(name, false, field));
			previous.addTable(new SchemaSnapshot.Table(name, "long", name));
			current.addTable(new SchemaSnapshot.Table(name, "long", "Merged"));
		}
		var before = previous.build();
		var now = current.build();
		SchemaCompatibility.precheck(before, now, false);
		var snapshot = SchemaCompatibility.checkAndMerge(before, now, false).snapshot();
		var candidates = snapshot.beans().get("Merged").deletedFields().get(1).dynamicBeans();
		assertEquals("A", candidates.get(1L));
		assertEquals("B", candidates.get(6L));
		var remapped = replaceField(before, "Second", new SchemaSnapshot.Field(1, "payload", "dynamic", "", "",
				java.util.Map.of(1L, "A", 6L, "C")));
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.precheck(remapped, now, false));
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.checkAndMerge(remapped, now, false));
	}

	private static SchemaSnapshot replaceField(SchemaSnapshot source, String owner, SchemaSnapshot.Field replacement) {
		var builder = new SchemaSnapshot.Builder().appVersion(source.appVersion());
		source.tables().values().forEach(builder::addTable);
		for (var bean : source.beans().values()) {
			if (!bean.name().equals(owner))
				builder.addBean(bean);
			else {
				var fields = new java.util.HashMap<>(bean.fields());
				fields.put(replacement.id(), replacement);
				builder.addBean(new SchemaSnapshot.Bean(owner, bean.isBeanKey(), fields.values(), bean.deletedFields().values()));
			}
		}
		return builder.build();
	}

	@Test
	public void additionsAreCompatibleButWireRemapsAndNestedChangesAreNot() throws Exception {
		var base = new SchemaAssembler().assemble(List.of(new tNodes()));
		var extended = new SchemaAssembler().assemble(List.of(new tNodes()));
		SchemaCompatibility.checkAndMerge(base, extended, false);
		var snapshot = SchemaCodecV4.encode(extended);
		var stored = SchemaCodecV4.decode(snapshot);
		SchemaCompatibility.checkAndMerge(stored, extended, false);
		var field = stored.beans().get(TIMER).fields().get(4);
		var candidates = new java.util.HashMap<>(field.dynamicBeans());
		candidates.put(BTimerPayload.TYPEID, "old.Payload");
		var remapped = replaceField(stored, TIMER, new SchemaSnapshot.Field(4, field.name(), field.typeName(),
				field.keyName(), field.valueName(), candidates));
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.checkAndMerge(remapped, extended, false));
		var broken = replaceField(stored, PAYLOAD, new SchemaSnapshot.Field(1, "nested", "string"));
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.checkAndMerge(broken, extended, false));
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
			assertTrue(app.getSchemaSnapshot().beans().containsKey(TIMER));
			var before = app.getSchemaSnapshot();
			assertThrows(IllegalStateException.class, () -> app.setSchemas(new SchemaSnapshot.Builder().build()));
			assertSame(before, app.getSchemaSnapshot());
			var table = new Zeze.Transaction.TableDynamic<>(app, "LateNodes", template);
			assertFalse(before.tables().containsKey(table.getName()));
			assertNotSame(before, app.getSchemaSnapshot());
			assertSame(template, table.getTemplate());
			assertSame(tNodes.SCHEMA, Schema.tableDefOf(table));
			var nested = new Zeze.Transaction.TableDynamic<>(app, "NestedNodes", table);
			assertSame(table, nested.getTemplate());
			assertSame(tNodes.SCHEMA, Schema.tableDefOf(nested));
			assertTrue(app.getSchemaSnapshot().tables().containsKey(nested.getName()));
			assertTrue(app.getSchemaSnapshot().tables().containsKey(table.getName()));
			var key = Zeze.Serialize.ByteBuffer.Allocate();
			key.WriteString("zeze.Schemas.V4." + conf.getServerId());
			var snapshot = SchemaCodecV4.decode(app.getDatabase("").requireDirectOperates().getDataWithVersion(key).data);
			assertTrue(snapshot.tables().containsKey(template.getName()));
			assertTrue(snapshot.tables().containsKey(table.getName()));
			assertTrue(snapshot.tables().containsKey(nested.getName()));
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

	private static class ClientApp extends AppBase {
		@Override
		public @org.jspecify.annotations.Nullable Application getZeze() {
			return null;
		}

		@Override
		protected void onStart() throws Exception {
			startModules();
		}
	}

	@Test
	public void clientUsesLinkedExtensionsWithoutZeze() throws Exception {
		for (boolean manualFirst : new boolean[]{true, false}) {
			try (var generated = new ClientApp(); var manual = new ClientApp()) {
				var created = generated.createModules(new Class<?>[]{ConcreteClientExtensionModule.class});
				assertEquals(1, created.length);
				assertInstanceOf(ConcreteClientExtensionModule.class, created[0]);
				generated.wireModules();
				manual.setModules(new ManualClientModule());
				manual.wireModules();
				var first = manualFirst ? manual : generated;
				var second = manualFirst ? generated : manual;
				first.start();
				second.start();
				first.stop();
				assertInstanceOf(BTimerPayload.class, CLIENT_ONLY_REGISTRY.require(BTimerPayload.TYPEID));
				assertInstanceOf(BTimerPayload.class, ManualClientModule.REGISTRY.require(BTimerPayload.TYPEID));
			}
		}
	}

	public static class ManualClientModule extends AbstractClientExtensionModule {
		static final DynamicRegistry REGISTRY =
				new DynamicRegistry(Schema.dynamicBeanOnly("test.manualClient").extensible().build());
		public static final Schema.ModuleDef SCHEMA = Schema.module().extend(REGISTRY, BTimerPayload.SCHEMA).build();

		@Override
		public void Start() {
			assertInstanceOf(BTimerPayload.class, REGISTRY.create(BTimerPayload.TYPEID));
		}
	}

	private static SchemaSnapshot container(String type) {
		return new SchemaSnapshot.Builder().addTable(new SchemaSnapshot.Table("t_container", "long", "Container"))
				.addBean(new SchemaSnapshot.Bean("Container", false,
						new SchemaSnapshot.Field(1, "entries", type, "long", "string", java.util.Map.of()))).build();
	}

	@Test
	public void mapAndSortedMapAreCompatibleInBothDirections() {
		var asMap = container("map");
		var asSorted = container("sortedmap");
		assertDoesNotThrow(() -> SchemaCompatibility.checkAndMerge(asMap, asSorted, false));
		assertDoesNotThrow(() -> SchemaCompatibility.checkAndMerge(asSorted, asMap, false));
	}

	@Test
	public void moduleCreationPreservesLinkedExtensions() throws Exception {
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
			app.assembleAndPrecheckSchema();
			assertNotNull(Zeze.Builtin.Timer.TimerCustomData.REGISTRY.create(BTimerPayload.TYPEID));
			assertTrue(app.getSchemaSnapshot().beans().containsKey(PAYLOAD));
			assertEquals(PAYLOAD, app.getSchemaSnapshot().beans().get(TIMER).fields().get(4).dynamicBeans().get(BTimerPayload.TYPEID));
		} finally {
			app.removeTable("", nodes);
		}
	}

	@Test
	public void lateAndInitialTablesShareLinkedExtensions() throws Exception {
		var assembler = new SchemaAssembler();
		var first = assembler.assembleRuntime(List.of(new tNodes()), 1);
		first.openTable("shard", tNodes.SCHEMA, pending -> assertTrue(pending.beans().containsKey(PAYLOAD)));
		assertTrue(first.snapshot().beans().containsKey(PAYLOAD));
		assertTrue(assembler.assemble(List.of(new tNodes())).beans().containsKey(PAYLOAD));
	}

	@Test
	public void onlyOneInstallationCanBeInFlight() throws Exception {
		var assembly = new SchemaAssembler().assembleRuntime(List.of(), 1);
		var before = assembly.snapshot();
		assembly.openTable("same", tNodes.SCHEMA, pending -> {
			var conflict = Schema.table("int", BNode.class);
			assertThrows(IllegalStateException.class, () -> assembly.openTable("same", conflict,
					ignored -> fail("recursive publication")));
			try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
				executor.submit(() -> {
					assertSame(before, assembly.snapshot());
					assertThrows(IllegalStateException.class, () -> assembly.openTable("same", conflict,
							ignored -> fail("concurrent publication")));
				}).get(5, java.util.concurrent.TimeUnit.SECONDS);
			}
		});
		assertEquals("long", assembly.snapshot().tables().get("same").keyName());
	}

	@Test
	public void manualSchemaAndTableRegistrationCommute() throws Exception {
		for (boolean manualFirst : new boolean[]{true, false}) {
			var conf = new Config();
			conf.setNoDatabase(true);
			conf.setServiceManager("disable");
			conf.setServerId(FastServerIds.takeoverPoolNext());
			conf.setDefaultTableConf(new Config.TableConf());
			var app = new Application("ManualOrder", conf);
			var db = new Config.DatabaseConf();
			db.setDatabaseUrl("manual_order_" + conf.getServerId());
			app.getDatabases().put("", new DatabaseMemory(null, db));
			var nodes = new tNodes();
			if (manualFirst)
				app.setSchemas(playerSchema("int"));
			app.addTable("", nodes);
			try {
				if (!manualFirst)
					app.setSchemas(playerSchema("int"));
				app.assembleAndPrecheckSchema();
				assertTrue(app.getSchemaSnapshot().beans().containsKey(PAYLOAD));
				assertTrue(app.getSchemaSnapshot().tables().containsKey("players"));
			} finally {
				app.removeTable("", nodes);
				app.getDatabase("").close();
			}
		}
	}
}
