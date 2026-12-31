package Zeze.Metadata;

import java.util.List;
import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Database;
import Zeze.Transaction.Table;
import Zeze.Util.Action2;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/** 每个 Application 独占一份。由 Application 串行修改，预检、开表和发布期间持有默认数据库锁。 */
public final class SchemaManager {
	private static final Logger logger = LogManager.getLogger(SchemaManager.class);

	private final Application app;
	private final Config conf;
	private boolean explicitlyConfigured;
	private volatile SchemaAssembler assembler = new SchemaAssembler();
	private volatile @Nullable SchemaRuntime runtime;
	private volatile @Nullable SchemaSnapshot lastReadSchema;

	public SchemaManager(Application app) {
		this.app = app;
		conf = app.getConfig();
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
		assembler.registerExtensions(definitions);
		explicitlyConfigured = true;
	}

	public void setManual(SchemaSnapshot manual) {
		if (manual.appVersion() != conf.getAppVersion())
			manual = manual.toBuilder().appVersion(conf.getAppVersion()).build();
		assembler = assembler.withManual(manual);
		explicitlyConfigured = true;
		runtime = null;
	}

	public void prepare(Iterable<? extends Table> tables) throws Exception {
		var next = assembler.assembleRuntime(tables, conf.getAppVersion());
		var snapshot = next.snapshot();
		// 仅首次且没有任何声明时跳过。显式空声明和所有表暂时缺席都需要检查历史。
		if (runtime == null && !explicitlyConfigured && snapshot.tables().isEmpty())
			return;
		runtime = next;
		lastReadSchema = null;
		var previous = readSchema(operations(), schemasKey()).snapshot();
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
		var target = existing != null ? existing : assembler.assembleRuntime(List.of(), conf.getAppVersion());
		target.openTable(name, definition, pending -> {
			var previous = precheck(pending);
			open.run(pending, previous);
			publish(pending);
		});
		if (existing == null)
			runtime = target;
	}

	private Database.Operates operations() {
		return app.getDatabase(conf.getDefaultTableConf().getDatabaseName()).requireDirectOperates();
	}

	private void backupTables(List<SchemaCompatibility.Backup> backups) throws Exception {
		for (var backup : backups) {
			var name = backup.tableName();
			var table = app.getTable(name);
			if (table != null && table.isMemory())
				continue;
			var db = table != null ? registeredDatabase(table)
					: app.getDatabase(conf.getTableConf(name).getDatabaseName());
			db.renameTable(name, "zeze_backup_" + name + "_" + backup.previousVersion());
		}
	}

	// 预检早于 Table.open()，此时 Table.getDatabase() 尚不可用。动态表也可能沿用模板的选库配置。
	private Database registeredDatabase(Table table) {
		for (var db : app.getDatabases().values()) {
			if (db.getTable(table.getName()) == table)
				return db;
		}
		throw new IllegalStateException("No registered database for table " + table.getName());
	}

	private record StoredSchema(@Nullable SchemaSnapshot snapshot, long version) {
	}

	private ByteBuffer schemasKey() {
		return ByteBuffer.encodeString("zeze.Schemas.V4." + conf.getServerId());
	}

	private StoredSchema readSchema(Database.Operates operations, ByteBuffer key) {
		var stored = operations.getDataWithVersion(key);
		if (stored == null || stored.data == null)
			return new StoredSchema(null, 0);
		try {
			return new StoredSchema(SchemaCodecV4.decode(stored.data), stored.version);
		} catch (Exception ex) {
			throw new IllegalStateException("Cannot decode V4 schemas for serverId=" + conf.getServerId(), ex);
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
		backupTables(SchemaCompatibility.precheck(previous, schemas, conf.getAllowSchemasReuseVariableIdWithSameType()));
	}

	private @Nullable SchemaSnapshot precheck(SchemaSnapshot schemas) throws Exception {
		var previous = readSchema(operations(), schemasKey()).snapshot();
		checkAndBackup(previous, schemas);
		return previous;
	}

	private void publish(SchemaSnapshot schemas) throws Exception {
		var operations = operations();
		var key = schemasKey();
		while (true) {
			var stored = readSchema(operations, key);
			if (olderAppVersion(schemas, stored.snapshot()))
				return;
			// CAS 冲突后重新读取并合并历史，不重复备份已打开的表。
			var result = SchemaCompatibility.checkAndMerge(stored.snapshot(), schemas,
					conf.getAllowSchemasReuseVariableIdWithSameType());
			if (!result.changed())
				return;
			var newData = SchemaCodecV4.encode(result.snapshot());
			var versionRc = operations.saveDataWithSameVersion(key, newData, stored.version());
			if (versionRc == null || versionRc.getValue())
				return;
		}
	}
}
