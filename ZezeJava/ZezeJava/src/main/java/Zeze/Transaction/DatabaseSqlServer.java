package Zeze.Transaction;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import Zeze.Application;
import Zeze.Config.DatabaseConf;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.KV;
import Zeze.Util.Task;
import Zeze.Util.ZezeCounter;
import com.alibaba.druid.pool.DruidDataSource;
import org.jspecify.annotations.Nullable;

/**
 * Microsoft SQL Server 数据库后端：KV 表与存储过程版 Operates（同版本保存、带租期全局锁）。
 */
public final class DatabaseSqlServer extends DatabaseJdbc {
	// 与 DatabaseMySql.keyOfLock 相同的固定 flag id（各后端库独立存储，仅保持字节一致）。
	private static final byte[] keyOfLock =
			("Zeze.AtomicOpenDatabase.Flag." + 5284111301429717881L).getBytes(StandardCharsets.UTF_8);

	private static final String saveDataWithSameVersionCall = "{CALL _ZezeSaveDataWithSameVersion_(?, ?, ?, ?)}";

	public DatabaseSqlServer(@Nullable Application zeze, DatabaseConf conf) {
		super(zeze, conf);
	}

	@Override
	protected void startDatabase() {
		super.startDatabase();
		setDirectOperates(getConf().isDisableOperates() ? new NullOperates() : new OperatesSqlServer());
	}

	@Override
	public Database.Table openTable(String name, int id) {
		return new TableSqlServer(name);
	}

	@Override
	public void renameTable(String oldName, String newName) throws Exception {
		assertGlobalLeaseValid();
		// 支持幂等重跑：源不存在而目标已存在视为已完成，均不存在则报错。
		try (var conn = requireDataSource().getConnection()) {
			if (!tableExists(conn, oldName)) {
				if (tableExists(conn, newName))
					return;
				throw new IllegalStateException("renameTable: source table not found: " + oldName);
			}
			String sql = "EXEC sp_rename '" + oldName + "', '" + newName + "'";
			try (var stmt = conn.prepareStatement(sql)) {
				stmt.executeUpdate();
			}
		}
	}

	private boolean tableExists(Connection conn, String name) throws SQLException {
		try (var ps = conn.prepareStatement("SELECT OBJECT_ID(?)")) {
			ps.setString(1, name);
			try (var rs = ps.executeQuery()) {
				return rs.next() && rs.getString(1) != null;
			}
		}
	}

	/** 运维手动清理 Operates 存储过程（正常启动由 Create or Alter 自动更新）。 */
	public void dropOperatesProcedures() {
		String[] drops = {
				"DROP PROCEDURE IF EXISTS _ZezeSaveDataWithSameVersion_",
				"DROP PROCEDURE IF EXISTS _ZezeSetInUse_",
				"DROP PROCEDURE IF EXISTS _ZezeClearInUse_",
		};
		try (var conn = requireDataSource().getConnection()) {
			conn.setAutoCommit(false);
			try {
				for (var sql : drops) {
					try (var ps = conn.prepareStatement(sql)) {
						ps.executeUpdate();
					}
				}
				conn.commit();
			} catch (SQLException e) {
				try {
					conn.rollback();
				} catch (SQLException suppressed) {
					e.addSuppressed(suppressed);
				}
				throw e;
			}
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		}
	}

	private static final ZezeCounter.LabeledObserverCreator sqlserverObserverCreator
			= ZezeCounter.instance.allocRunTimeObserverCreator("sqlserver_operation", "operation");
	private static final ZezeCounter.LongObserver sqlserverSelectCounter
			= sqlserverObserverCreator.labelValues("select");
	private static final ZezeCounter.LongObserver sqlserverDeleteCounter
			= sqlserverObserverCreator.labelValues("delete");
	private static final ZezeCounter.LongObserver sqlserverReplaceCounter
			= sqlserverObserverCreator.labelValues("replace");

	private final class OperatesSqlServer implements Operates {
		// 全局启动锁租期（秒），到期自动可接管。
		private static final int LOCK_LEASE_SECONDS = 600;

		@Override
		public boolean tryLock() {
			// 锁行 version 存租期到期 UTC 秒数（0=空闲，>0=持锁至该时刻），到期即可接管。
			var createRecordSql = """
					BEGIN TRY
					    insert into _ZezeDataWithVersion_ values(?, ?, 0)
					END TRY
					BEGIN CATCH
					    if ERROR_NUMBER() not in (2627, 2601)
					    begin
					        ; THROW
					    end
					END CATCH""";
			var lockSql = "UPDATE _ZezeDataWithVersion_ SET version=DATEDIFF_BIG(second, '1970-01-01', SYSUTCDATETIME())+"
					+ LOCK_LEASE_SECONDS
					+ " WHERE id=? AND version<=DATEDIFF_BIG(second, '1970-01-01', SYSUTCDATETIME())";
			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);
				try (var cmd = connection.prepareStatement(createRecordSql)) {
					cmd.setBytes(1, keyOfLock);
					cmd.setBytes(2, ByteBuffer.Empty);
					cmd.executeUpdate();
				}
				try (var cmd = connection.prepareStatement(lockSql)) {
					cmd.setBytes(1, keyOfLock);
					return cmd.executeUpdate() == 1;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public void unlock() {
			var unlockSql = "UPDATE _ZezeDataWithVersion_ SET version=0 WHERE id=?";
			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);
				try (var cmd = connection.prepareStatement(unlockSql)) {
					cmd.setBytes(1, keyOfLock);
					cmd.executeUpdate();
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public void setInUse(int localId, String global) {
			// 并发首启可能触发 1205 死锁，有限次重试。
			for (int i = 0; i < 64; ++i) {
				try (var connection = requireDataSource().getConnection()) {
					connection.setAutoCommit(true);
					try (var cmd = connection.prepareCall("{CALL _ZezeSetInUse_(?, ?, ?)}")) {
						cmd.setInt(1, localId);
						cmd.setBytes(2, global.getBytes(StandardCharsets.UTF_8));
						cmd.registerOutParameter(3, Types.INTEGER);
						cmd.executeUpdate();
						switch (cmd.getInt(3)) {
						case 0:
							return;
						case 1:
							throw new IllegalStateException("Unknown Error");
						case 2:
							throw new IllegalStateException("Instance Exist");
						case 3:
							throw new IllegalStateException("Insert LocalId Failed");
						case 4:
							throw new IllegalStateException("Global Not Equals");
						case 5:
							throw new IllegalStateException("Insert Global Failed");
						case 6:
							throw new IllegalStateException("Instance Greater Than One But No Global");
						default:
							throw new IllegalStateException("UnknownReturnValue");
						}
					}
				} catch (SQLException e) {
					// 优先匹配 SQL Server 死锁错误码 1205（兼容非英文区域化消息）
					if (e.getErrorCode() != 1205
							&& (e.getMessage() == null || !e.getMessage().toLowerCase().contains("deadlock")))
						throw Task.forceThrow(e);
				}
			}
			throw new IllegalStateException("setInUse Deadlock");
		}

		@Override
		public int clearInUse(int localId, String global) {
			for (int i = 0; i < 64; ++i) {
				try (var connection = requireDataSource().getConnection()) {
					connection.setAutoCommit(true);
					try (var cmd = connection.prepareCall("{CALL _ZezeClearInUse_(?, ?, ?)}")) {
						cmd.setInt(1, localId);
						cmd.setBytes(2, global.getBytes(StandardCharsets.UTF_8));
						cmd.registerOutParameter(3, Types.INTEGER);
						cmd.executeUpdate();
						// Clear 不报告错误，直接返回。
						return cmd.getInt(3);
					}
				} catch (SQLException e) {
					if (e.getErrorCode() != 1205
							&& (e.getMessage() == null || !e.getMessage().toLowerCase().contains("deadlock")))
						throw Task.forceThrow(e);
				}
			}
			throw new IllegalStateException("clearInUse Deadlock");
		}

		@Override
		public @Nullable DataWithVersion getDataWithVersion(ByteBuffer key) {
			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);
				String sql = "SELECT data,version FROM _ZezeDataWithVersion_ WHERE id=?";
				try (var cmd = connection.prepareStatement(sql)) {
					cmd.setBytes(1, key.CopyIf());
					try (var reader = cmd.executeQuery()) {
						if (reader.next()) {
							var result = new DataWithVersion();
							result.data = ByteBuffer.Wrap(reader.getBytes(1));
							result.version = reader.getLong(2);
							return result;
						}
						return null;
					}
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public KV<Long, Boolean> saveDataWithSameVersion(ByteBuffer key, ByteBuffer data, long version) {
			if (key.isEmpty())
				throw new IllegalArgumentException("key is empty.");

			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);
				try (var cmd = connection.prepareCall(saveDataWithSameVersionCall)) {
					cmd.setBytes(1, key.CopyIf()); // @id
					cmd.setBytes(2, data.CopyIf()); // @data
					cmd.registerOutParameter(3, Types.BIGINT); // @version
					cmd.setLong(3, version);
					cmd.registerOutParameter(4, Types.INTEGER); // @ReturnValue return code
					cmd.executeUpdate();
					return switch (cmd.getInt(4)) {
						case 0 -> KV.create(cmd.getLong(3), true);
						case 2 -> KV.create(0L, false);
						// 3=并发更新版本未命中，4=并发首插重复键，均返回 false 供上层 CAS 重试
						case 3 -> KV.create(0L, false);
						case 4 -> KV.create(0L, false);
						default -> throw new IllegalStateException("Procedure SaveDataWithSameVersion Exec Error.");
					};
				}
			} catch (SQLException e) {
				if (isTransientWriteConflict(e))
					return KV.create(0L, false);
				throw Task.forceThrow(e);
			}
		}

		public OperatesSqlServer() {
			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(false);
				try {
					String TableDataWithVersion = "BEGIN TRY "
							+ "if not exists (select * from sysobjects where name='_ZezeDataWithVersion_' and xtype='U') "
							+ "CREATE TABLE _ZezeDataWithVersion_ (id VARBINARY("
							+ eMaxKeyLength
							+ ") NOT NULL PRIMARY KEY, data VARBINARY(MAX) NOT NULL, version bigint NOT NULL); "
							+ "END TRY BEGIN CATCH IF ERROR_NUMBER() <> 2714 BEGIN ; THROW; END END CATCH";
					try (var cmd = connection.prepareStatement(TableDataWithVersion)) {
						cmd.executeUpdate();
					}

					// 全过程 XACT_ABORT ON + TRY/CATCH 防未提交事务泄漏；@id 与 PK 定长对齐防隐式转换范围扫描，
					// 并发首插用 MERGE WITH (UPDLOCK, HOLDLOCK) 消除 RangeS-S -> RangeI-N 1205 死锁并兼容 XACT_ABORT ON。
					String ProcSaveDataWithSameVersion = "Create or Alter procedure _ZezeSaveDataWithSameVersion_\n"
							+ "                        @id VARBINARY(" + eMaxKeyLength + "),\n"
							+ """
							                        @data VARBINARY(MAX),
							                        @version bigint output,
							                        @ReturnValue int output
							                    as
							                    begin
							                        SET NOCOUNT ON;
							                        SET XACT_ABORT ON;
							                        set @ReturnValue=1
							                        BEGIN TRY
							                            BEGIN TRANSACTION
							                            DECLARE @currentversion bigint
							                            select @currentversion=version from _ZezeDataWithVersion_ where id = @id
							                            if @@ROWCOUNT > 0
							                            begin
							                                if @currentversion <> @version
							                                begin
							                                    set @ReturnValue=2
							                                    ROLLBACK TRANSACTION
							                                    return 2
							                                end
							                                set @currentversion = @currentversion + 1
							                                -- 更新带版本条件：并发写者双双通过前置校验时，无条件UPDATE丢失更新
							                                update _ZezeDataWithVersion_ set data = @data, version = @currentversion
							                                    where id = @id and version = @version
							                                if @@rowcount = 1
							                                begin
							                                    set @version = @currentversion
							                                    set @ReturnValue=0
							                                    COMMIT TRANSACTION
							                                    return 0
							                                end
							                                set @ReturnValue=3
							                                ROLLBACK TRANSACTION
							                                return 3
							                            end

							                            MERGE _ZezeDataWithVersion_ WITH (UPDLOCK, HOLDLOCK) AS target
							                            USING (SELECT @id AS id, @data AS data, @version AS version) AS src
							                            ON target.id = src.id
							                            WHEN NOT MATCHED THEN
							                                INSERT (id, data, version) VALUES (src.id, src.data, src.version);
							                            if @@ROWCOUNT = 0
							                            begin
							                                set @ReturnValue=4
							                                ROLLBACK TRANSACTION
							                                return 4
							                            end
							                            set @ReturnValue=0
							                            COMMIT TRANSACTION
							                            return 0
							                        END TRY
							                        BEGIN CATCH
							                            if @@TRANCOUNT > 0 ROLLBACK TRANSACTION;
							                            THROW
							                        END CATCH
							                    end""";
					try (var cmd = connection.prepareStatement(ProcSaveDataWithSameVersion)) {
						cmd.executeUpdate();
					}

					String TableInstances = "BEGIN TRY "
							+ "if not exists (select * from sysobjects where name='_ZezeInstances_' and xtype='U') "
							+ "CREATE TABLE _ZezeInstances_ (localid int NOT NULL PRIMARY KEY); "
							+ "END TRY BEGIN CATCH IF ERROR_NUMBER() <> 2714 BEGIN ; THROW; END END CATCH";
					try (var cmd = connection.prepareStatement(TableInstances)) {
						cmd.executeUpdate();
					}
					// zeze_global 使用 _ZezeDataWithVersion_ 存储。

					// 并发插入用 MERGE WITH (HOLDLOCK) 兼容 XACT_ABORT ON；全过程 TRY/CATCH 防止错误时泄漏 TABLOCKX 事务。
					String ProcSetInUse = """
							Create or Alter procedure _ZezeSetInUse_
							                        @localid int,
							                        @global VARBINARY(MAX),
							                        @ReturnValue int output
							                    as
							                    begin
							                        SET NOCOUNT ON;
							                        SET XACT_ABORT ON;
							                        set @ReturnValue=1
							                        BEGIN TRY
							                            BEGIN TRANSACTION
							                            -- 登记和退出共用实例表独占锁，持有到 global 更新提交。
							                            if exists (select localid from _ZezeInstances_ with (tablockx) where localid = @localid)
							                            begin
							                                set @ReturnValue=2
							                                ROLLBACK TRANSACTION
							                                return 2
							                            end
							                            MERGE _ZezeInstances_ WITH (UPDLOCK, HOLDLOCK) AS target
							                            USING (SELECT @localid AS localid) AS src
							                            ON target.localid = src.localid
							                            WHEN NOT MATCHED THEN
							                                INSERT (localid) VALUES (src.localid);
							                            if @@ROWCOUNT = 0
							                            begin
							                                set @ReturnValue=3
							                                ROLLBACK TRANSACTION
							                                return 3
							                            end
							                            DECLARE @currentglobal VARBINARY(MAX)
							                            declare @emptybinary varbinary(""" + eMaxKeyLength + ")\n"
							+ "                            set @emptybinary = convert(varbinary(" + eMaxKeyLength + "), '')\n"
							+ """
							                            select @currentglobal=data from _ZezeDataWithVersion_ where id=@emptybinary
							                            if @@rowcount > 0
							                            begin
							                                if @currentglobal <> @global
							                                begin
							                                    set @ReturnValue=4
							                                    ROLLBACK TRANSACTION
							                                    return 4
							                                end
							                            end
							                            else
							                            begin
							                                MERGE _ZezeDataWithVersion_ WITH (UPDLOCK, HOLDLOCK) AS target
							                                USING (SELECT @emptybinary AS id, @global AS data, CAST(0 AS bigint) AS version) AS src
							                                ON target.id = src.id
							                                WHEN NOT MATCHED THEN
							                                    INSERT (id, data, version) VALUES (src.id, src.data, src.version);
							                                if @@ROWCOUNT = 0
							                                begin
							                                    select @currentglobal=data from _ZezeDataWithVersion_ where id=@emptybinary
							                                    if @@rowcount > 0 and @currentglobal <> @global
							                                    begin
							                                        set @ReturnValue=4
							                                        ROLLBACK TRANSACTION
							                                        return 4
							                                    end
							                                end
							                            end
							                            DECLARE @InstanceCount int
							                            set @InstanceCount=0
							                            select @InstanceCount=count(*) from _ZezeInstances_
							                            if @InstanceCount = 1
							                            begin
							                                set @ReturnValue=0
							                                COMMIT TRANSACTION
							                                return 0
							                            end
							                            if DATALENGTH(@global)=0
							                            begin
							                                set @ReturnValue=6
							                                ROLLBACK TRANSACTION
							                                return 6
							                            end
							                            set @ReturnValue=0
							                            COMMIT TRANSACTION
							                            return 0
							                        END TRY
							                        BEGIN CATCH
							                            if @@TRANCOUNT > 0 ROLLBACK TRANSACTION;
							                            THROW
							                        END CATCH
							                    end""";
					try (var cmd = connection.prepareStatement(ProcSetInUse)) {
						cmd.executeUpdate();
					}

					// localid不存在时不报错，总是继续后面的清除判断（实例可能已先退出）；全过程 TRY/CATCH + XACT_ABORT ON 防泄漏 TABLOCKX 事务。
					String ProcClearInUse = """
							Create or Alter procedure _ZezeClearInUse_
								@localid int,
								@global VARBINARY(MAX),
								@ReturnValue int output
							as
							begin
								SET NOCOUNT ON;
								SET XACT_ABORT ON;
								set @ReturnValue=1
								BEGIN TRY
									BEGIN TRANSACTION
									delete from _ZezeInstances_ with (tablockx) where localid=@localid
									DECLARE @InstanceCount int
									set @InstanceCount=0
									select @InstanceCount=count(*) from _ZezeInstances_
									if @InstanceCount = 0
									begin
										declare @emptybinary varbinary(""" + eMaxKeyLength + ")\n"
							+ "										set @emptybinary = convert(varbinary(" + eMaxKeyLength + "), '')\n"
							+ """
										delete from _ZezeDataWithVersion_ where id=@emptybinary
									end
									set @ReturnValue=0
									COMMIT TRANSACTION
									return 0
								END TRY
								BEGIN CATCH
									if @@TRANCOUNT > 0 ROLLBACK TRANSACTION;
									THROW
								END CATCH
							end""";
					try (var cmd = connection.prepareStatement(ProcClearInUse)) {
						cmd.executeUpdate();
					}
					connection.commit();
				} catch (SQLException e) {
					try {
						connection.rollback();
					} catch (SQLException suppressed) {
						e.addSuppressed(suppressed);
					}
					throw e;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}
	}

	private final class TableSqlServer extends Database.AbstractKVTable {
		private final String name;
		private final boolean isNew;
		private volatile boolean dropped;

		@Override
		public DatabaseSqlServer getDatabase() {
			return DatabaseSqlServer.this;
		}

		public String getName() {
			return name;
		}

		@Override
		public boolean isNew() {
			return isNew;
		}

		public TableSqlServer(String name) {
			this.name = name;

			// isNew 仅用来在Schemas比较的时候可选的忽略被删除的表，这里没有跟Create原子化。
			try (var connection = requireDataSource().getConnection()) {
				DatabaseMetaData meta = connection.getMetaData();
				try (ResultSet resultSet = meta.getTables(null, null, this.name, new String[]{"TABLE"})) {
					isNew = !resultSet.next();
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}

			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);

				String sql = "BEGIN TRY "
						+ "if not exists (select * from sysobjects where name='"
						+ getName() + "' and xtype='U') CREATE TABLE "
						+ getName() + "(id VARBINARY("
						+ eMaxKeyLength
						+ ") NOT NULL PRIMARY KEY, value VARBINARY(MAX) NOT NULL); "
						+ "END TRY BEGIN CATCH IF ERROR_NUMBER() <> 2714 BEGIN ; THROW; END END CATCH";
				try (var cmd = connection.prepareStatement(sql)) {
					cmd.executeUpdate();
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public void close() {
		}

		@Override
		public @Nullable ByteBuffer find(ByteBuffer key) {
			if (dropped)
				return null;

			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);

				String sql = "SELECT value FROM " + getName() + " WHERE id = ?";
				// 是否可以重用 SqlCommand
				try (var cmd = connection.prepareStatement(sql)) {
					cmd.setBytes(1, key.CopyIf());
					try (var reader = cmd.executeQuery()) {
						if (reader.next()) {
							byte[] value = reader.getBytes(1);
							if (timeBegin != 0) // 统计禁用时零开销
								sqlserverSelectCounter.observe(System.nanoTime() - timeBegin);
							return ByteBuffer.Wrap(value);
						}
						if (timeBegin != 0) // 统计禁用时零开销
							sqlserverSelectCounter.observe(System.nanoTime() - timeBegin);
						return null;
					}
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public void remove(Transaction t, ByteBuffer key) {
			if (dropped)
				return;

			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			var my = (JdbcTrans)t;
			String sql = "DELETE FROM " + getName() + " WHERE id=?";
			try (var cmd = my.conn.prepareStatement(sql)) {
				cmd.setBytes(1, key.CopyIf());
				cmd.executeUpdate();
				if (timeBegin != 0) // 统计禁用时零开销
					sqlserverDeleteCounter.observe(System.nanoTime() - timeBegin);
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public void replace(Transaction t, ByteBuffer key, ByteBuffer value) {
			if (dropped)
				return;

			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			checkKvKeyLength(name, key);
			var my = (JdbcTrans)t;
			String sql = "update " + getName() + " set value=? where id=?"
					+ " if @@rowcount = 0 and @@error = 0 insert into " + getName() + " values(?,?)";
			try (var cmd = my.conn.prepareStatement(sql)) {
				var keyCopy = key.CopyIf();
				var valueCopy = value.CopyIf();
				cmd.setBytes(1, valueCopy);
				cmd.setBytes(2, keyCopy); // key在update与insert两分支中各传一次
				cmd.setBytes(3, keyCopy);
				cmd.setBytes(4, valueCopy);
				cmd.executeUpdate();
				if (timeBegin != 0) // 统计禁用时零开销
					sqlserverReplaceCounter.observe(System.nanoTime() - timeBegin);
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public long walk(TableWalkHandleRaw callback) throws Exception {
			return walk(callback, true);
		}

		@Override
		public long walkKey(TableWalkKeyRaw callback) throws Exception {
			return walkKey(callback, true);
		}

		@Override
		public long walkDesc(TableWalkHandleRaw callback) throws Exception {
			return walk(callback, false);
		}

		@Override
		public long walkKeyDesc(TableWalkKeyRaw callback) throws Exception {
			return walkKey(callback, false);
		}

		private long walk(TableWalkHandleRaw callback, boolean asc) throws Exception {
			if (dropped)
				return 0;

			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);

				String sql = "SELECT id,value FROM " + getName();
				if (asc)
					sql += " ORDER BY id";
				else
					sql += " ORDER BY id DESC";

				try (var cmd = connection.prepareStatement(sql)) {
					long count = 0;
					try (var reader = cmd.executeQuery()) {
						while (reader.next()) {
							byte[] key = reader.getBytes(1);
							byte[] value = reader.getBytes(2);
							++count;
							if (!callback.handle(key, value)) {
								break;
							}
						}
					}
					return count;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		private long walkKey(TableWalkKeyRaw callback, boolean asc) throws Exception {
			if (dropped)
				return 0;

			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);

				String sql = "SELECT id FROM " + getName();
				if (asc)
					sql += " ORDER BY id";
				else
					sql += " ORDER BY id DESC";
				try (var cmd = connection.prepareStatement(sql)) {
					long count = 0;
					try (var reader = cmd.executeQuery()) {
						while (reader.next()) {
							byte[] key = reader.getBytes(1);
							++count;
							if (!callback.handle(key)) {
								break;
							}
						}
					}
					return count;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public @Nullable ByteBuffer walk(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkHandleRaw callback) throws Exception {
			if (dropped || proposeLimit <= 0)
				return null;

			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);

				String sql = "SELECT top (?) id,value FROM " + getName()
						+ (exclusiveStartKey != null ? " WHERE id > ?" : "")
						+ " ORDER BY id";
				try (var cmd = connection.prepareStatement(sql)) {
					cmd.setInt(1, proposeLimit);
					if (exclusiveStartKey != null)
						cmd.setBytes(2, exclusiveStartKey.CopyIf());

					byte[] lastKey = null;
					try (var reader = cmd.executeQuery()) {
						while (reader.next()) {
							lastKey = reader.getBytes(1);
							if (!callback.handle(lastKey, reader.getBytes(2)))
								break;
						}
					}
					return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public @Nullable ByteBuffer walkKey(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkKeyRaw callback) throws Exception {
			if (dropped || proposeLimit <= 0)
				return null;

			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);

				String sql = "SELECT top (?) id FROM " + getName()
						+ (exclusiveStartKey != null ? " WHERE id > ?" : "")
						+ " ORDER BY id";
				try (var cmd = connection.prepareStatement(sql)) {
					cmd.setInt(1, proposeLimit);
					if (exclusiveStartKey != null)
						cmd.setBytes(2, exclusiveStartKey.CopyIf());

					byte[] lastKey = null;
					try (var reader = cmd.executeQuery()) {
						while (reader.next()) {
							lastKey = reader.getBytes(1);
							if (!callback.handle(lastKey))
								break;
						}
					}
					return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public @Nullable ByteBuffer walkDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkHandleRaw callback) throws Exception {
			if (dropped || proposeLimit <= 0)
				return null;

			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);

				String sql = "SELECT top (?) id,value FROM " + getName()
						+ (exclusiveStartKey != null ? " WHERE id < ?" : "")
						+ " ORDER BY id DESC";
				try (var cmd = connection.prepareStatement(sql)) {
					cmd.setInt(1, proposeLimit);
					if (exclusiveStartKey != null)
						cmd.setBytes(2, exclusiveStartKey.CopyIf());

					byte[] lastKey = null;
					try (var reader = cmd.executeQuery()) {
						while (reader.next()) {
							lastKey = reader.getBytes(1);
							if (!callback.handle(lastKey, reader.getBytes(2)))
								break;
						}
					}
					return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public @Nullable ByteBuffer walkKeyDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkKeyRaw callback) throws Exception {
			if (dropped || proposeLimit <= 0)
				return null;

			try (var connection = requireDataSource().getConnection()) {
				connection.setAutoCommit(true);

				String sql = "SELECT top (?) id FROM " + getName()
						+ (exclusiveStartKey != null ? " WHERE id < ?" : "")
						+ " ORDER BY id DESC";
				try (var cmd = connection.prepareStatement(sql)) {
					cmd.setInt(1, proposeLimit);
					if (exclusiveStartKey != null)
						cmd.setBytes(2, exclusiveStartKey.CopyIf());

					byte[] lastKey = null;
					try (var reader = cmd.executeQuery()) {
						while (reader.next()) {
							lastKey = reader.getBytes(1);
							if (!callback.handle(lastKey))
								break;
						}
					}
					return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public boolean isDropped() {
			return dropped;
		}

		@Override
		public void drop() {
			assertGlobalLeaseValid();
			if (dropped)
				return;

			var sql = "DROP TABLE IF EXISTS " + name;
			try (var conn = requireDataSource().getConnection()) {
				conn.setAutoCommit(true);
				try (var ps = conn.prepareStatement(sql)) {
					dropped = true; // set flag before real drop.
					ps.executeUpdate();
				}
			} catch (SQLException e) {
				dropped = false; // rollback
				throw Task.forceThrow(e);
			}
		}

		@Override
		public long getSize() {
			return dropped ? -1 : queryLong1(requireDataSource(), "SELECT count_big(*) FROM " + name);
		}

		@Override
		public long getSizeApproximation() {
			return dropped ? -1 :
					queryLong1(requireDataSource(), "SELECT p.rows FROM sys.partitions p WHERE p.object_id = OBJECT_ID('"
							+ name + "') AND p.index_id IN (0, 1);"); // -- 0=堆表, 1=聚集索引
		}
	}

	private volatile boolean leaseFenceTableReady;

	@Override
	public boolean isTransientWriteConflict(Throwable e) {
		return hasSqlConflict(e, se -> {
			int code = se.getErrorCode();
			return code == 1205 || code == 1222 || code == 3960 || "40001".equals(se.getSQLState());
		});
	}

	@Override
	public void ensureLeaseFenceTable() {
		if (leaseFenceTableReady)
			return;
		var ddl = "BEGIN TRY "
				+ "IF NOT EXISTS (SELECT * FROM sysobjects WHERE name='" + LeaseFence.TABLE_NAME + "' AND xtype='U') "
				+ "CREATE TABLE " + LeaseFence.TABLE_NAME + " ("
				+ "deployment_id NVARCHAR(128) COLLATE Latin1_General_100_BIN2 NOT NULL, "
				+ "permission_epoch BIGINT NOT NULL, "
				+ "slot_id INT NOT NULL, "
				+ "state SMALLINT NOT NULL, "
				+ "seq BIGINT NOT NULL, "
				+ "PRIMARY KEY (deployment_id, permission_epoch, slot_id)); "
				+ "END TRY BEGIN CATCH "
				+ "IF ERROR_NUMBER() <> 2714 BEGIN ; THROW; END "
				+ "END CATCH";
		try (var conn = requireDataSource().getConnection()) {
			conn.setAutoCommit(true);
			try (var ps = conn.prepareStatement(ddl)) {
				ps.executeUpdate();
			}
			leaseFenceTableReady = true;
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		}
	}

	@Override
	protected String sqlSelectFloorForShare() {
		return "SELECT seq FROM " + LeaseFence.TABLE_NAME + " WITH (HOLDLOCK, ROWLOCK) "
				+ "WHERE deployment_id=? AND permission_epoch=" + LeaseFence.FLOOR_SENTINEL_EPOCH
				+ " AND slot_id=" + LeaseFence.FLOOR_SENTINEL_SLOT_ID;
	}

	@Override
	protected void ensureFloorSentinelRowImpl(String deploymentId) {
		var sql = "BEGIN TRY "
				+ "INSERT INTO " + LeaseFence.TABLE_NAME
				+ " (deployment_id, permission_epoch, slot_id, state, seq) VALUES (?, "
				+ LeaseFence.FLOOR_SENTINEL_EPOCH + ", " + LeaseFence.FLOOR_SENTINEL_SLOT_ID + ", "
				+ LeaseFence.STATE_FLOOR + ", 0); "
				+ "END TRY BEGIN CATCH "
				+ "IF ERROR_NUMBER() NOT IN (2627, 2601) BEGIN ; THROW; END "
				+ "END CATCH";
		for (int attempt = 1; attempt <= 16; attempt++) {
			try (var conn = requireDataSource().getConnection()) {
				conn.setAutoCommit(true);
				try (var ps = conn.prepareStatement(sql)) {
					ps.setString(1, deploymentId);
					ps.executeUpdate();
					return;
				}
			} catch (SQLException e) {
				if (attempt < 16 && isTransientWriteConflict(e)) {
					sleepBeforeDeadlockRetry(attempt, e);
					continue;
				}
				throw Task.forceThrow(e);
			}
		}
	}

	@Override
	protected void advanceFloorSentinel(Connection conn, String deploymentId, long minActiveEpoch) throws SQLException {
		var sql = "MERGE INTO " + LeaseFence.TABLE_NAME + " WITH (UPDLOCK, HOLDLOCK) AS t "
				+ "USING (VALUES (?, " + LeaseFence.FLOOR_SENTINEL_EPOCH + ", " + LeaseFence.FLOOR_SENTINEL_SLOT_ID
				+ ", ?)) AS s(deployment_id, permission_epoch, slot_id, seq) "
				+ "ON t.deployment_id = s.deployment_id AND t.permission_epoch = s.permission_epoch AND t.slot_id = s.slot_id "
				+ "WHEN MATCHED THEN UPDATE SET seq = CASE WHEN t.seq < s.seq THEN s.seq ELSE t.seq END "
				+ "WHEN NOT MATCHED THEN INSERT (deployment_id, permission_epoch, slot_id, state, seq) "
				+ "VALUES (s.deployment_id, s.permission_epoch, s.slot_id, " + LeaseFence.STATE_FLOOR + ", s.seq);";
		try (var ps = conn.prepareStatement(sql)) {
			ps.setString(1, deploymentId);
			ps.setLong(2, minActiveEpoch);
			ps.executeUpdate();
		}
	}

	@Override
	protected String sqlGcRevokedFencesChunk() {
		return "DELETE TOP (" + GC_REVOKED_FENCES_BATCH_SIZE + ") FROM " + LeaseFence.TABLE_NAME
				+ " WHERE deployment_id=? AND permission_epoch>? AND permission_epoch<?";
	}

	@Override
	public void activateFenceSlot(String deploymentId, long permissionEpoch, int slotId) {
		// 使用 MERGE WITH (UPDLOCK, HOLDLOCK) 替代 TRY INSERT CATCH 2627，避免 SET XACT_ABORT ON 下主键冲突与 1205 升级死锁
		var sql = "MERGE INTO " + LeaseFence.TABLE_NAME + " WITH (UPDLOCK, HOLDLOCK) AS t "
				+ "USING (VALUES (?, ?, ?)) AS s(deployment_id, permission_epoch, slot_id) "
				+ "ON t.deployment_id = s.deployment_id AND t.permission_epoch = s.permission_epoch AND t.slot_id = s.slot_id "
				+ "WHEN NOT MATCHED THEN INSERT (deployment_id, permission_epoch, slot_id, state, seq) "
				+ "VALUES (s.deployment_id, s.permission_epoch, s.slot_id, " + LeaseFence.STATE_ACTIVE + ", 0);";
		activateFenceSlotWithFloorGuard(deploymentId, permissionEpoch, slotId, sql);
	}

	@Override
	public void revokeFenceEpoch(String deploymentId, long permissionEpoch, int maxSlots) {
		ensureLeaseFenceTable();
		var sql = "MERGE INTO " + LeaseFence.TABLE_NAME + " WITH (UPDLOCK, HOLDLOCK) AS t "
				+ "USING (VALUES (?, ?, ?)) AS s(deployment_id, permission_epoch, slot_id) "
				+ "ON t.deployment_id = s.deployment_id AND t.permission_epoch = s.permission_epoch AND t.slot_id = s.slot_id "
				+ "WHEN MATCHED THEN UPDATE SET state = " + LeaseFence.STATE_REVOKED + " "
				+ "WHEN NOT MATCHED THEN INSERT (deployment_id, permission_epoch, slot_id, state, seq) "
				+ "VALUES (s.deployment_id, s.permission_epoch, s.slot_id, " + LeaseFence.STATE_REVOKED + ", 0);";
		for (int attempt = 1; attempt <= 16; attempt++) {
			try (var conn = requireDataSource().getConnection()) {
				conn.setAutoCommit(false);
				try (var ps = conn.prepareStatement(sql)) {
					for (int slot = 0; slot < maxSlots; slot++) {
						ps.setString(1, deploymentId);
						ps.setLong(2, permissionEpoch);
						ps.setInt(3, slot);
						ps.addBatch();
					}
					ps.executeBatch();
					conn.commit();
					return;
				} catch (Throwable ex) {
					try {
						conn.rollback();
					} catch (SQLException re) {
						ex.addSuppressed(re);
					}
					if (attempt < 16 && isTransientWriteConflict(ex)) {
						sleepBeforeDeadlockRetry(attempt, ex);
						continue;
					}
					throw ex;
				}
			} catch (SQLException e) {
				if (attempt < 16 && isTransientWriteConflict(e)) {
					sleepBeforeDeadlockRetry(attempt, e);
					continue;
				}
				throw Task.forceThrow(e);
			}
		}
	}

	public static long queryLong1(DruidDataSource dataSource, String sql) {
		try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sql); var rs = ps.executeQuery()) {
			return rs.next() ? rs.getLong(1) : -1;
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		}
	}
}
