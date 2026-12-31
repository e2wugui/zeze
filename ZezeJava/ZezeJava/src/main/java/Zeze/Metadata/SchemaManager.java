package Zeze.Metadata;

import java.util.ArrayList;
import java.util.List;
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
	private boolean explicitlyConfigured;
	private final ArrayList<Schema.Extension> pendingExtensions = new ArrayList<>();
	private volatile SchemaAssembler assembler = new SchemaAssembler();
	private volatile @Nullable SchemaRuntime runtime;
	private volatile @Nullable SchemaSnapshot lastReadSchema;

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

	public void registerExtensions(List<Schema.Extension> definitions) {
		pendingExtensions.addAll(definitions);
		explicitlyConfigured = true;
	}

	/** 生成的 Bean/Data 共用进程级类型索引。应用构造成功且开始启动后才整批发布。 */
	public void activateExtensions() {
		if (!pendingExtensions.isEmpty()) {
			assembler.registerExtensions(pendingExtensions);
			pendingExtensions.clear();
		}
	}

	public void setManual(SchemaSnapshot manual) {
		long appVersion = store.appVersion();
		if (manual.appVersion() != appVersion)
			manual = manual.toBuilder().appVersion(appVersion).build();
		assembler = assembler.withManual(manual);
		explicitlyConfigured = true;
		runtime = null;
	}

	public void prepare(Iterable<? extends Table> tables) throws Exception {
		activateExtensions();
		var next = assembler.assembleRuntime(tables, store.appVersion());
		var snapshot = next.snapshot();
		// 仅首次且没有任何声明时跳过。显式空声明和所有表暂时缺席都需要检查历史。
		if (runtime == null && !explicitlyConfigured && snapshot.tables().isEmpty())
			return;
		runtime = next;
		lastReadSchema = null;
		var previous = readSchema().snapshot();
		lastReadSchema = previous;
		checkAndBackup(previous, snapshot);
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

	private static boolean olderAppVersion(SchemaSnapshot current, @Nullable SchemaSnapshot previous) {
		if (previous == null || Long.compareUnsigned(current.appVersion(), previous.appVersion()) >= 0)
			return false;
		logger.info("Skipping schema upgrade for older app version");
		return true;
	}

	private void checkAndBackup(@Nullable SchemaSnapshot previous, SchemaSnapshot schemas) throws Exception {
		if (previous == null || olderAppVersion(schemas, previous))
			return;
		backupTables(SchemaCompatibility.precheck(previous, schemas, store.allowReuseVariableIdWithSameType()));
	}

	private @Nullable SchemaSnapshot precheck(SchemaSnapshot schemas) throws Exception {
		var previous = readSchema().snapshot();
		checkAndBackup(previous, schemas);
		return previous;
	}

	private void publish(SchemaSnapshot schemas) throws Exception {
		while (true) {
			var stored = readSchema();
			if (olderAppVersion(schemas, stored.snapshot()))
				return;
			// CAS 冲突后重新读取并合并历史，不重复备份已打开的表。
			var result = SchemaCompatibility.checkAndMerge(stored.snapshot(), schemas,
					store.allowReuseVariableIdWithSameType());
			if (!result.changed())
				return;
			var newData = SchemaCodecV4.encode(result.snapshot());
			if (store.compareAndSave(newData, stored.version()))
				return;
		}
	}
}
