package Zeze.Metadata;

import java.util.List;
import Zeze.Metadata.SchemaAssembler.Assembly;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Table;
import Zeze.Util.Action2;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/** 编排元数据装配、兼容预检、物理表备份与 CAS 发布。调用方负责串行与启动锁。 */
public final class SchemaManager {
	private static final Logger logger = LogManager.getLogger(SchemaManager.class);
	private static final int MAX_PUBLISH_RETRIES = 128;

	public record StoredData(IByteBuffer data, long version) {
	}

	/** 宿主的持久化元数据存储、版本策略与物理表备份端口。 */
	public interface Store {
		long appVersion();

		boolean allowReuseVariableIdWithSameType();

		@Nullable StoredData read();

		boolean compareAndSave(ByteBuffer data, long expectedVersion);

		void backupTable(String tableName, int previousVersion) throws Exception;

		default String description() {
			return "";
		}
	}

	private final Store store;
	private volatile SchemaAssembler assembler = new SchemaAssembler();
	private volatile @Nullable Assembly runtime;
	private volatile @Nullable SchemaSnapshot lastReadSchema;
	private volatile boolean upgradeSkipped;

	public SchemaManager(Store store) {
		this.store = store;
	}

	public @Nullable SchemaSnapshot current() {
		var active = runtime;
		return active != null ? active.snapshot() : assembler.manual();
	}

	/** 开表时用于构建关系表的历史快照。发布成功不会用写入结果覆盖它。 */
	public @Nullable SchemaSnapshot stored() {
		return lastReadSchema;
	}

	/** 最近一次 prepare 是否因当前应用版本早于库内元数据版本而跳过升级。 */
	public boolean isUpgradeSkipped() {
		return upgradeSkipped;
	}

	public void setManual(SchemaSnapshot manual) {
		long appVersion = store.appVersion();
		if (manual.appVersion() != appVersion)
			manual = manual.toBuilder().appVersion(appVersion).build();
		assembler = new SchemaAssembler(manual);
		runtime = null;
	}

	public void prepare(Iterable<? extends Table> tables) throws Exception {
		var next = assembler.assembleRuntime(tables, store.appVersion());
		var snapshot = next.snapshot();
		// 仅首次且没有任何声明时跳过。显式空声明和所有表暂时缺席都需要检查历史。
		if (runtime == null && assembler.manual() == null && snapshot.tables().isEmpty()) {
			upgradeSkipped = false;
			return;
		}
		runtime = next;
		lastReadSchema = null;
		upgradeSkipped = false;
		var previous = readSchema().snapshot();
		lastReadSchema = previous;
		if (previous != null && SchemaCompatibility.isOlderAppVersion(snapshot, previous)) {
			SchemaCompatibility.verifyRollback(previous, snapshot);
			upgradeSkipped = true;
			logger.info("Skipping schema upgrade for older app version with matching schema");
			return;
		}
		if (previous != null)
			backupTables(SchemaCompatibility.precheck(previous, snapshot, store.allowReuseVariableIdWithSameType()));
	}

	/**
	 * DDL 全部成功后以 CAS 发布元数据，与 prepare 共用启动锁。
	 * DDL 成功但发布前崩溃时，tryAlter 根据物理列目录幂等重放。
	 */
	public void publish() throws Exception {
		var current = current();
		if (current != null)
			publish(current);
	}

	/** 增量只在开表、DDL 和发布全部成功后才对 current() 可见。 */
	public void openTable(String name, Schema.TableDef definition,
						  Action2<SchemaSnapshot, @Nullable SchemaSnapshot> open) throws Exception {
		var existing = runtime;
		var target = existing != null ? existing : assembler.assembleRuntime(List.of(), store.appVersion());
		target.openTable(name, definition, pending -> {
			var previous = precheck(pending);
			open.run(pending, previous);
			publish(pending);
		});
		if (existing == null)
			runtime = target;
	}

	private void backupTables(List<SchemaCompatibility.Backup> backups) throws Exception {
		for (var backup : backups)
			store.backupTable(backup.tableName(), backup.previousVersion());
	}

	private record StoredSchema(@Nullable SchemaSnapshot snapshot, long version) {
	}

	private StoredSchema readSchema() {
		var stored = store.read();
		if (stored == null)
			return new StoredSchema(null, 0);
		try {
			return new StoredSchema(SchemaCodecV4.decode(stored.data()), stored.version());
		} catch (Exception ex) {
			var desc = store.description();
			throw new IllegalStateException(
					desc.isEmpty() ? "Cannot decode V4 schemas" : "Cannot decode V4 schemas for " + desc, ex);
		}
	}

	private void checkAndBackup(@Nullable SchemaSnapshot previous, SchemaSnapshot schemas) throws Exception {
		if (previous == null)
			return;
		if (SchemaCompatibility.isOlderAppVersion(schemas, previous)) {
			SchemaCompatibility.verifyRollback(previous, schemas);
			logger.info("Skipping schema upgrade for older app version with matching schema");
			return;
		}
		backupTables(SchemaCompatibility.precheck(previous, schemas, store.allowReuseVariableIdWithSameType()));
	}

	private @Nullable SchemaSnapshot precheck(SchemaSnapshot schemas) throws Exception {
		var previous = readSchema().snapshot();
		checkAndBackup(previous, schemas);
		return previous;
	}

	private void publish(SchemaSnapshot schemas) throws Exception {
		for (int attempt = 0; attempt < MAX_PUBLISH_RETRIES; attempt++) {
			var stored = readSchema();
			var previous = stored.snapshot();
			if (previous != null && SchemaCompatibility.isOlderAppVersion(schemas, previous)) {
				SchemaCompatibility.verifyRollback(previous, schemas);
				logger.info("Skipping schema publish for older app version with matching schema");
				return;
			}
			// CAS 冲突后重新读取并合并历史，不重复备份已打开的表。
			var result = SchemaCompatibility.checkAndMerge(previous, schemas,
					store.allowReuseVariableIdWithSameType());
			if (!result.changed())
				return;
			var newData = SchemaCodecV4.encode(result.snapshot());
			if (store.compareAndSave(newData, stored.version()))
				return;
			Thread.onSpinWait();
		}
		var desc = store.description();
		throw new IllegalStateException(desc.isEmpty()
				? "Failed to publish schemas after " + MAX_PUBLISH_RETRIES + " CAS retries"
				: "Failed to publish schemas for " + desc + " after " + MAX_PUBLISH_RETRIES + " CAS retries");
	}
}
