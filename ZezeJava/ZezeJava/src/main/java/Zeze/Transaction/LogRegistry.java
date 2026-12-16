package Zeze.Transaction;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import Zeze.Application;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Collections.LogBean;
import Zeze.Transaction.Logs.LogBinaryValue;
import Zeze.Transaction.Logs.LogBoolValue;
import Zeze.Transaction.Logs.LogByteValue;
import Zeze.Transaction.Logs.LogDecimalValue;
import Zeze.Transaction.Logs.LogDoubleValue;
import Zeze.Transaction.Logs.LogFloatValue;
import Zeze.Transaction.Logs.LogIntValue;
import Zeze.Transaction.Logs.LogLongValue;
import Zeze.Transaction.Logs.LogQuaternionValue;
import Zeze.Transaction.Logs.LogShortValue;
import Zeze.Transaction.Logs.LogStringValue;
import Zeze.Transaction.Logs.LogVector2Value;
import Zeze.Transaction.Logs.LogVector2IntValue;
import Zeze.Transaction.Logs.LogVector3Value;
import Zeze.Transaction.Logs.LogVector3IntValue;
import Zeze.Transaction.Logs.LogVector4Value;
import Zeze.Util.LongConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/** 变更日志解码器与动态字段注册表：按 typeId 注册并反序列化完整的 Log 载荷。 */
public final class LogRegistry {
	private LogRegistry() {
	}

	@FunctionalInterface
	public interface LogDecoder {
		/** 返回全新的完整解码值，解码失败不得修改已发布的源载荷。 */
		Log decode(int variableId, IByteBuffer input);
	}

	record Factory(String typeName, LogDecoder decoder) {
	}

	private static final LongConcurrentHashMap<Factory> factories = new LongConcurrentHashMap<>();

	static final int DYNAMIC_FIELD_LOG = Bean.hash32("Zeze.Transaction.DynamicFieldLog");
	private static final ConcurrentHashMap<DynamicField.Id, DynamicField> dynamicFields = new ConcurrentHashMap<>();

	static {
		register(batch -> {
			batch.register(LogBoolValue.TYPE_ID, "LogBool", LogBoolValue::decode);
			batch.register(LogByteValue.TYPE_ID, "LogByte", LogByteValue::decode);
			batch.register(LogShortValue.TYPE_ID, "LogShort", LogShortValue::decode);
			batch.register(LogIntValue.TYPE_ID, "LogInt", LogIntValue::decode);
			batch.register(LogLongValue.TYPE_ID, "LogLong", LogLongValue::decode);
			batch.register(LogFloatValue.TYPE_ID, "LogFloat", LogFloatValue::decode);
			batch.register(LogDoubleValue.TYPE_ID, "LogDouble", LogDoubleValue::decode);
			batch.register(LogBinaryValue.TYPE_ID, "LogBinary", LogBinaryValue::decode);
			batch.register(LogStringValue.TYPE_ID, "LogString", LogStringValue::decode);
			batch.register(LogDecimalValue.TYPE_ID, "LogDecimal", LogDecimalValue::decode);
			batch.register(LogVector2Value.TYPE_ID, "LogVector2", LogVector2Value::decode);
			batch.register(LogVector2IntValue.TYPE_ID, "LogVector2Int", LogVector2IntValue::decode);
			batch.register(LogVector3Value.TYPE_ID, "LogVector3", LogVector3Value::decode);
			batch.register(LogVector3IntValue.TYPE_ID, "LogVector3Int", LogVector3IntValue::decode);
			batch.register(LogVector4Value.TYPE_ID, "LogVector4", LogVector4Value::decode);
			batch.register(LogQuaternionValue.TYPE_ID, "LogQuaternion", LogQuaternionValue::decode);
			batch.register(LogBean.TYPE_ID, "LogBean", LogBean::decode);
			batch.register(LogDynamicValue.TYPE_ID, "LogDynamic", LogDynamicValue::decode);
		});
	}

	public static void registerTables(Application app) {
		registerTables(app.getTables().values());
	}

	public static void registerTable(Table table) {
		register(table::registerLogs);
	}

	/** 收集完整依赖并验证冲突。调用成功返回后再接收相关表的日志。 */
	public static void registerTables(Iterable<? extends Table> tables) {
		register(batch -> {
			for (var table : tables)
				table.registerLogs(batch);
		});
	}

	/** 在同一批次中收集并验证日志声明，例如 register(Order::registerLogs)。 */
	public static void register(Consumer<LogRegistration> schema) {
		var batch = new LogRegistration();
		schema.accept(batch);
		publish(batch);
	}

	// 只对发布者串行化。解码无锁，不能与尚未完成的首次注册竞争。
	private static synchronized void publish(LogRegistration batch) {
		batch.dynamicFields.forEach((id, field) -> LogRegistration.checkDynamicField(dynamicFields.get(id), field));
		batch.factories.forEach((id, factory) -> LogRegistration.checkFactory(id, factories.get(id), factory));
		batch.factories.forEach(factories::putIfAbsent);
		batch.dynamicFields.forEach((id, field) -> {
			field.seal();
			dynamicFields.putIfAbsent(id, field);
		});
	}

	static DynamicField requireDynamicField(DynamicField.Id id) {
		var field = dynamicFields.get(id);
		if (field == null)
			throw new IllegalStateException("unknown dynamic field " + id);
		return field;
	}

	/** 写入 LogBean 子日志的头部。 */
	public static void encodeChildHeader(ByteBuffer bb, Log log, @Nullable DynamicField field) {
		bb.WriteInt4(field != null ? DYNAMIC_FIELD_LOG : log.getTypeId());
		bb.WriteUInt(log.getVariableId());
		if (field != null) {
			field.encodeId(bb);
			bb.WriteInt4(log.getTypeId());
		}
	}

	public static Log decode(int typeId, int variableId, IByteBuffer input) {
		if (typeId == DYNAMIC_FIELD_LOG) {
			var field = requireDynamicField(DynamicField.Id.decode(input));
			return field.decodeLog(input.ReadInt4(), variableId, input);
		}
		var factory = factories.get(typeId);
		if (factory == null)
			throw new UnsupportedOperationException("unknown log typeId=" + typeId);
		return factory.decoder().decode(variableId, input);
	}
}
