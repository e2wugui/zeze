package Zeze.Metadata;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Serialize.ByteBuffer;
import demo.Module1.BSimple;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 直接针对 SchemaManager.Store 端口测试生命周期编排、CAS 重试、备份与失败隔离。 */
@Fast
public class TestSchemaManager {
	private static final class MemoryStore implements SchemaManager.Store {
		long appVersion;
		boolean allowReuse;
		byte @Nullable [] data;
		long version;
		int saveAttempts;
		boolean conflictNextSave;
		boolean alwaysConflictSave;
		@Nullable SchemaSnapshot concurrentUpdate;
		final List<String> backups = new ArrayList<>();

		@Override
		public long appVersion() {
			return appVersion;
		}

		@Override
		public boolean allowReuseVariableIdWithSameType() {
			return allowReuse;
		}

		@Override
		public SchemaManager.@Nullable StoredData read() {
			return data == null ? null : new SchemaManager.StoredData(ByteBuffer.Wrap(data), version);
		}

		@Override
		public boolean compareAndSave(ByteBuffer next, long expectedVersion) {
			saveAttempts++;
			if (alwaysConflictSave)
				return false;
			if (conflictNextSave) {
				conflictNextSave = false;
				if (concurrentUpdate != null) {
					data = SchemaCodecV4.encode(concurrentUpdate).Copy();
					version++;
				}
				return false;
			}
			if (expectedVersion != version)
				return false;
			data = next.Copy();
			version++;
			return true;
		}

		@Override
		public void backupTable(String tableName, int previousVersion) {
			backups.add(tableName + ":" + previousVersion);
		}

		@Override
		public String description() {
			return "memory-store";
		}

		SchemaSnapshot decoded() {
			assertNotNull(data);
			return SchemaCodecV4.decode(ByteBuffer.Wrap(data));
		}
	}

	private static SchemaSnapshot versionedTable(String table, int version, long appVersion) {
		return new SchemaSnapshot.Builder()
				.appVersion(appVersion)
				.addBean(new SchemaSnapshot.Bean("Val", false))
				.addTable(new SchemaSnapshot.Table(table, "long", "Val", version))
				.build();
	}

	@Test
	public void prepareBackupAndCasPublishPreserveStoredBaseline() throws Exception {
		var store = new MemoryStore();
		var initial = versionedTable("items", 0, 1);
		store.data = SchemaCodecV4.encode(initial).Copy();
		store.version = 1;
		store.appVersion = 2;

		var manager = new SchemaManager(store);
		manager.setManual(versionedTable("items", 1, 2));
		manager.prepare(List.of());
		assertEquals(List.of("items:0"), store.backups);
		assertEquals(initial, manager.stored());

		store.conflictNextSave = true;
		store.concurrentUpdate = initial.toBuilder()
				.addTable(new SchemaSnapshot.Table("peer", "long", "Val", 0))
				.build();
		manager.publish();
		manager.publish();

		assertEquals(2, store.saveAttempts);
		assertEquals(List.of("items:0"), store.backups);
		assertEquals(initial, manager.stored());
		var saved = store.decoded();
		assertEquals(1, saved.tables().get("items").version());
		assertTrue(saved.tables().containsKey("peer"));
	}

	@Test
	public void openTablePassesPreviousExplicitlyAndLeavesStateCleanOnFailure() throws Exception {
		var store = new MemoryStore();
		var existing = versionedTable("existing", 0, 1);
		store.data = SchemaCodecV4.encode(existing).Copy();
		store.version = 1;
		store.appVersion = 1;

		var manager = new SchemaManager(store);
		var def = Schema.table("long", BSimple.class);
		assertThrows(IllegalStateException.class, () -> manager.openTable("late", def, (pending, previous) -> {
			assertTrue(pending.tables().containsKey("late"));
			assertEquals(existing, previous);
			throw new IllegalStateException("open failed");
		}));
		assertNull(manager.current());
		assertNull(manager.stored());

		var seenPrevious = new AtomicReference<SchemaSnapshot>();
		manager.openTable("late", def, (pending, previous) -> seenPrevious.set(previous));
		assertEquals(existing, seenPrevious.get());
		assertNotNull(manager.current());
		assertTrue(manager.current().tables().containsKey("late"));
		assertTrue(store.decoded().tables().containsKey("existing"));
		assertTrue(store.decoded().tables().containsKey("late"));
	}

	@Test
	public void corruptPayloadIncludesStoreDescription() {
		var store = new MemoryStore();
		var bad = ByteBuffer.Allocate();
		bad.WriteInt(-1);
		store.data = bad.Copy();

		var manager = new SchemaManager(store);
		manager.setManual(versionedTable("items", 0, 1));
		var ex = assertThrows(IllegalStateException.class, () -> manager.prepare(List.of()));
		assertTrue(ex.getMessage().contains("memory-store"), ex::getMessage);
	}

	@Test
	public void olderAppVersionAllowsMatchingSchemaAndRejectsDiffs() throws Exception {
		var store = new MemoryStore();
		var deleted = new SchemaSnapshot.Field(9, "legacy", "int");
		var active = new SchemaSnapshot.Field(1, "value", "long");
		var newer = new SchemaSnapshot.Builder().appVersion(5)
				.addBean(new SchemaSnapshot.Bean("Val", false, List.of(active), List.of(deleted)))
				.addTable(new SchemaSnapshot.Table("items", "long", "Val", 1))
				.addTable(new SchemaSnapshot.Table("newer_only", "long", "Val", 0))
				.build();
		store.data = SchemaCodecV4.encode(newer).Copy();
		store.version = 1;
		store.appVersion = 3;

		var manager = new SchemaManager(store);
		// 表版本或字段结构不一致时，旧版必须拒绝启动。
		manager.setManual(versionedTable("items", 0, 3));
		assertThrows(IllegalStateException.class, () -> manager.prepare(List.of()));
		assertFalse(manager.isUpgradeSkipped());

		// 活动结构完全一致（允许忽略库内历史 deletedFields 与缺席表）时，纯代码回滚放行且不降写版本。
		var matching = new SchemaSnapshot.Builder().appVersion(3)
				.addBean(new SchemaSnapshot.Bean("Val", false, active))
				.addTable(new SchemaSnapshot.Table("items", "long", "Val", 1))
				.build();
		manager.setManual(matching);
		manager.prepare(List.of());
		assertTrue(manager.isUpgradeSkipped());
		assertTrue(store.backups.isEmpty());
		assertEquals(newer, manager.stored());
		manager.publish();
		assertEquals(0, store.saveAttempts);

		// 再次升级到更高版本后恢复正常预检与备份。
		store.appVersion = 6;
		manager.setManual(new SchemaSnapshot.Builder().appVersion(6)
				.addBean(new SchemaSnapshot.Bean("Val", false, active))
				.addTable(new SchemaSnapshot.Table("items", "long", "Val", 2))
				.build());
		manager.prepare(List.of());
		assertFalse(manager.isUpgradeSkipped());
		assertEquals(List.of("items:1"), store.backups);
	}

	@Test
	public void openTableUsesLinkedExtensionsWithoutPrepare() throws Exception {
		var store = new MemoryStore();
		store.appVersion = 1;
		var manager = new SchemaManager(store);
		manager.openTable("nodes", Zeze.Builtin.Timer.tNodes.SCHEMA, (pending, previous) -> {
			assertNull(previous);
			assertTrue(pending.beans().containsKey("demo.Game.BTimerPayload"));
		});
		assertTrue(store.decoded().beans().containsKey("demo.Game.BTimerPayload"));
	}

	@Test
	public void publishFailsAfterExhaustingCasRetries() throws Exception {
		var store = new MemoryStore();
		store.appVersion = 1;
		store.alwaysConflictSave = true;
		var manager = new SchemaManager(store);
		manager.setManual(versionedTable("items", 0, 1));
		manager.prepare(List.of());
		var ex = assertThrows(IllegalStateException.class, manager::publish);
		assertTrue(ex.getMessage().contains("memory-store"), ex::getMessage);
		assertTrue(store.saveAttempts > 1);
	}
}
