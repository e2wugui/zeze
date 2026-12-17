package Zeze.Transaction;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Objects;

import Zeze.Transaction.Collections.LogMeta;
import Zeze.Transaction.Collections.LogOneMeta;
import org.jspecify.annotations.Nullable;

/** 单次接收端日志注册的收集上下文，供生成代码和手写 schema 使用。 */
public final class LogRegistration {
	private final HashSet<Class<? extends Bean>> visited = new HashSet<>();
	final HashMap<Integer, LogRegistry.Factory> factories = new HashMap<>();
	final HashMap<DynamicField.Id, DynamicField> dynamicFields = new HashMap<>();

	LogRegistration() {
	}

	/** 先标记再递归。CollOne 始终按声明类构造，抽象基类只记录访问并参与递归。 */
	public boolean enter(Class<? extends Bean> type) {
		Objects.requireNonNull(type, "type");
		if (visited.contains(type))
			return false;
		var meta = Modifier.isAbstract(type.getModifiers()) ? null : LogOneMeta.get(type);
		visited.add(type);
		if (meta != null)
			register(meta);
		return true;
	}

	/** 仅持有 Class 时使用。生成代码之间直接调用 registerLogs。 */
	public void includeBean(Class<? extends Bean> type) {
		Objects.requireNonNull(type, "type");
		if (visited.contains(type))
			return;
		try {
			var method = type.getMethod("registerLogs", LogRegistration.class);
			if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class)
				throw new IllegalStateException("expected public static void registerLogs(LogRegistration) on "
						+ type.getName());
			// 手写 Bean 的公开注册方法可能声明在其他包的非公开类中。
			if (!method.canAccess(null) && !method.trySetAccessible())
				throw new IllegalStateException("cannot access registerLogs(LogRegistration) on " + type.getName());
			method.invoke(null, this);
			var owner = method.getDeclaringClass();
			if (!visited.contains(owner))
				throw new IllegalStateException("registerLogs did not enter " + owner.getName());
			// 继承的静态方法只登记父类，CollOne 还需要实际传入的声明类。
			if (owner != type)
				enter(type);
		} catch (NoSuchMethodException missing) {
			throw new IllegalStateException("missing static registerLogs(LogRegistration) on " + type.getName(), missing);
		} catch (InvocationTargetException e) {
			if (e.getCause() instanceof RuntimeException re)
				throw re;
			if (e.getCause() instanceof Error err)
				throw err;
			throw new IllegalStateException("cannot register log schema for " + type.getName(), e.getCause());
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("cannot register log schema for " + type.getName(), e);
		}
	}

	public void register(DynamicField field) {
		Objects.requireNonNull(field, "field");
		var old = dynamicFields.putIfAbsent(field.id, field);
		checkDynamicField(old, field);
	}

	/** 让自定义日志和所属 Bean 的其他依赖在同一批次发布。 */
	public void register(int typeId, String typeName, LogRegistry.LogDecoder decoder) {
		Objects.requireNonNull(typeName, "typeName");
		Objects.requireNonNull(decoder, "decoder");
		if (typeId == LogRegistry.DYNAMIC_FIELD_LOG)
			throw new IllegalArgumentException("reserved dynamic log typeId=" + typeId);
		if (decoder instanceof LogMeta meta && meta.isDynamicFieldBound())
			throw new IllegalArgumentException("register the owning dynamic field: " + meta.logTypeName());
		var factory = new LogRegistry.Factory(typeName, decoder);
		var old = factories.putIfAbsent(typeId, factory);
		checkFactory(typeId, old, factory);
	}

	public void register(LogMeta meta) {
		Objects.requireNonNull(meta, "meta");
		register(meta.logTypeId(), meta.logTypeName(), meta);
	}

	static void checkDynamicField(@Nullable DynamicField old, DynamicField field) {
		if (old != null && old != field)
			throw new IllegalStateException("duplicate dynamic field " + field.id);
	}

	static void checkFactory(int id, LogRegistry.@Nullable Factory old, LogRegistry.Factory factory) {
		if (old != null && !old.typeName().equals(factory.typeName()))
			throw new IllegalStateException("duplicate log typeId=" + id + ": "
					+ old.typeName() + " & " + factory.typeName());
	}
}
