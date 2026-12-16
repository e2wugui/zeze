package Zeze.Util;

import java.io.File;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.jar.JarFile;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Serialize.Quaternion;
import Zeze.Serialize.Encodable;
import Zeze.Serialize.Vector2;
import Zeze.Serialize.Vector2Int;
import Zeze.Serialize.Vector3;
import Zeze.Serialize.Vector3Int;
import Zeze.Serialize.Vector4;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import org.jspecify.annotations.Nullable;

/** 反射工具集：调试模式探测、MethodHandle/StackWalker 封装、类路径扫描与类型名稳定化。 */
public class Reflect {
	public static final boolean inDebugMode = !"true".equalsIgnoreCase(System.getProperty("noDebugMode")) &&
			ManagementFactory.getRuntimeMXBean().getInputArguments().toString().indexOf("-agentlib:jdwp") > 0;
	public static final MethodHandles.Lookup lookup = MethodHandles.lookup();
	public static final StackWalker stackWalker = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
	public static final MethodHandle supplierMH;
	private static final HashMap<Class<?>, String> stableNameMap = new HashMap<>(32);
	private static final HashMap<Class<?>, Class<?>> boxClassMap = new HashMap<>(16);

	static {
		try {
			supplierMH = lookup.findVirtual(Supplier.class, "get", MethodType.methodType(Object.class));
		} catch (ReflectiveOperationException e) {
			throw new ExceptionInInitializerError(e);
		}

		stableNameMap.put(boolean.class, "bool");
		stableNameMap.put(Boolean.class, "bool");
		stableNameMap.put(byte.class, "byte");
		stableNameMap.put(Byte.class, "byte");
		stableNameMap.put(short.class, "short");
		stableNameMap.put(Short.class, "short");
		stableNameMap.put(int.class, "int");
		stableNameMap.put(Integer.class, "int");
		stableNameMap.put(long.class, "long");
		stableNameMap.put(Long.class, "long");
		stableNameMap.put(float.class, "float");
		stableNameMap.put(Float.class, "float");
		stableNameMap.put(double.class, "double");
		stableNameMap.put(Double.class, "double");
		stableNameMap.put(Binary.class, "binary");
		stableNameMap.put(String.class, "string");
		stableNameMap.put(char.class, "char");
		stableNameMap.put(Character.class, "char");
		stableNameMap.put(Vector2.class, "vector2");
		stableNameMap.put(Vector3.class, "vector3");
		stableNameMap.put(Vector4.class, "vector4");
		stableNameMap.put(Quaternion.class, "quaternion");
		stableNameMap.put(Vector2Int.class, "vector2int");
		stableNameMap.put(Vector3Int.class, "vector3int");

		stableNameMap.put(BigDecimal.class, "decimal");

		boxClassMap.put(void.class, Void.class);
		boxClassMap.put(boolean.class, Boolean.class);
		boxClassMap.put(char.class, Character.class);
		boxClassMap.put(byte.class, Byte.class);
		boxClassMap.put(short.class, Short.class);
		boxClassMap.put(int.class, Integer.class);
		boxClassMap.put(long.class, Long.class);
		boxClassMap.put(float.class, Float.class);
		boxClassMap.put(double.class, Double.class);
	}

	private final HashMap<String, Method> methods = new HashMap<>();

	public Reflect(Class<?> cls) {
		for (var c = cls; c != null; c = c.getSuperclass()) {
			for (var method : c.getDeclaredMethods()) {
				// 仅收集协议处理方法（Process* 且单参数为 Protocol 子类），用于读取事务与派发注解
				if (method.getName().startsWith("Process") && method.getParameterCount() == 1
						&& Protocol.class.isAssignableFrom(method.getParameters()[0].getType()))
					methods.putIfAbsent(method.getName(), method);
			}
		}
	}

	public static void checkDefaultConstructor(Class<?> cls) {
		try {
			cls.getDeclaredConstructor((Class<?>[])null).setAccessible(true);
		} catch (NoSuchMethodException e) {
			throw Task.forceThrow(e);
		}
	}

	public static MethodHandle getDefaultConstructor(Class<?> cls) {
		try {
			var ctorMethod = cls.getDeclaredConstructor((Class<?>[])null);
			ctorMethod.setAccessible(true);
			return lookup.unreflectConstructor(ctorMethod);
		} catch (ReflectiveOperationException e) {
			throw Task.forceThrow(e);
		}
	}

	public TransactionLevel getTransactionLevel(String methodName, TransactionLevel def) {
		var method = methods.get(methodName);
		if (method == null)
			return def;

		var annotation = method.getAnnotation(TransactionLevelAnnotation.class);
		return annotation != null ? annotation.Level() : def;
	}

	public DispatchMode getDispatchMode(String methodName, DispatchMode def) {
		var method = methods.get(methodName);
		if (method == null)
			return def;

		var annotation = method.getAnnotation(DispatchModeAnnotation.class);
		return annotation != null ? annotation.mode() : def;
	}

	public static String getStableName(Class<?> cls) {
		// 支持的 Zeze/Gen/Types/ 类型。
		var name = stableNameMap.get(cls);
		if (name != null)
			return name;
		if (Encodable.class.isAssignableFrom(cls))
			return cls.getName();
		throw new UnsupportedOperationException("Unsupported type: " + cls.getName());
	}

	public static String getStableName(Class<?> cls, Class<?> tplCls) {
		return cls.getName() + '<' + getStableName(tplCls) + '>';
	}

	public static String getStableName(Class<?> cls, Class<?> tplCls1,
												Class<?> tplCls2) {
		return cls.getName() + '<' + getStableName(tplCls1) + ", " + getStableName(tplCls2) + '>';
	}

	@SuppressWarnings("unchecked")
	public static <T> T cast(Object obj) {
		return (T)obj;
	}

	private static void collectClassFromPath(String parent, File path,
											 ArrayList<String> classNames) {
		var files = path.listFiles();
		if (files != null) {
			for (var file : files) {
				var fn = file.getName();
				if (file.isDirectory()) {
					if (!fn.equals("META-INF"))
						collectClassFromPath(parent + fn + '.', file, classNames);
				} else if (fn.endsWith(".class") && !fn.equals("module-info.class"))
					classNames.add(parent + fn.substring(0, fn.length() - 6));
			}
		}
	}

	public static ArrayList<String> collectClassNamesFromPath(String path) {
		var classNames = new ArrayList<String>();
		collectClassFromPath("", new File(path), classNames);
		return classNames;
	}

	public static ArrayList<String> collectClassNamesFromJar(String jarFile) throws IOException {
		try (var jf = new JarFile(jarFile)) {
			return collectClassNamesFromJar(jf);
		}
	}

	public static ArrayList<String> collectClassNamesFromJar(JarFile jarFile) {
		var classNames = new ArrayList<String>();
		for (var e = jarFile.entries(); e.hasMoreElements(); ) {
			var fn = e.nextElement().getName();
			if (fn.endsWith(".class") && !fn.startsWith("META-INF/") && !fn.endsWith("module-info.class"))
				classNames.add(fn.substring(0, fn.length() - 6).replace('/', '.'));
		}
		return classNames;
	}

	public static ArrayList<String> collectAllClassNames(@Nullable Predicate<String> cpFilter) {
		var isWin = System.getProperty("os.name").toLowerCase().startsWith("win");
		var classNames = new ArrayList<String>();
		for (var cp : System.getProperty("java.class.path").split(isWin ? ";" : ":")) {
			if (cpFilter == null || cpFilter.test(cp)) {
				var file = new File(cp);
				if (file.isDirectory())
					collectClassFromPath("", file, classNames);
				else {
					try (var jf = new JarFile(file)) {
						for (var e = jf.entries(); e.hasMoreElements(); ) {
							var fn = e.nextElement().getName();
							if (fn.endsWith(".class") && !fn.startsWith("META-INF/") && !fn.endsWith("module-info.class"))
								classNames.add(fn.substring(0, fn.length() - 6).replace('/', '.'));
						}
					} catch (IOException ignored) {
					}
				}
			}
		}
		return classNames;
	}

	public static String [] collectClassPaths(ClassLoader classLoader) {
		var isWin = System.getProperty("os.name").toLowerCase().startsWith("win");
		return System.getProperty("java.class.path").split(isWin ? ";" : ":");
	}

	public static @Nullable Class<?> getBoxClass(Class<?> primitiveClass) {
		return boxClassMap.get(primitiveClass);
	}

	/** 与日志类型号保持一致，基本类型和对应的装箱类型共用一个缓存键。 */
	@SuppressWarnings("unchecked")
	public static <T> Class<T> boxedClass(Class<T> type) {
		return type.isPrimitive() ? (Class<T>)boxClassMap.getOrDefault(type, type) : type;
	}
}
