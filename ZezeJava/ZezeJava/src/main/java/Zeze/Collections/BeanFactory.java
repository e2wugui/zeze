package Zeze.Collections;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Modifier;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Transaction.DynamicBean;
import Zeze.Transaction.DynamicData;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.TypedSerializable;
import Zeze.Util.FastLock;
import Zeze.Util.LongHashMap;
import Zeze.Util.Reflect;
import Zeze.Util.StableHash;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 根据类型标识（typeId）在运行时查找并创建 Bean 或 Data。
 *
 * <p>通常，dynamic 字段在定义时声明所有候选 Bean，
 * 由生成器生成类型映射和对象创建代码。
 *
 * <p>队列、定时器等通用组件无法预先确定业务数据类型，
 * 可以通过 BeanFactory 在运行时解析类型，
 * 从而支持无须预先声明候选 Bean 的 dynamic 字段。
 *
 * <p>同一类型的 Bean 和 Data 共享 typeId，
 * 工厂分别维护两者的类型映射。
 *
 * @see DynamicBean
 * @see DynamicData
 */
public final class BeanFactory {
	private static final Logger logger = LogManager.getLogger(BeanFactory.class);
	private static final MethodHandle EMPTY_DATA_FACTORY
			= MethodHandles.constant(EmptyBean.Data.class, EmptyBean.Data.instance);
	private static final LongHashMap<Object> allClassNameMap = new LongHashMap<>();
	private static final LongHashMap<Object> allDataClassNameMap = new LongHashMap<>();
	// Bean 与 Data 注册表共用同一读写锁，避免 findClass 与 findDataClass 并发加载时锁序反转死锁。
	private static final ReentrantReadWriteLock.ReadLock allMapReadLock;
	private static final ReentrantReadWriteLock.WriteLock allMapWriteLock;

	static {
		var rwLock = new ReentrantReadWriteLock();
		allMapReadLock = rwLock.readLock();
		allMapWriteLock = rwLock.writeLock();
	}

	private final LongHashMap<MethodHandle> writingBeanFactory = new LongHashMap<>();
	private final FastLock writingBeanFactoryLock = new FastLock();
	private volatile @Nullable LongHashMap<MethodHandle> readingBeanFactory;
	private final LongHashMap<MethodHandle> writingDataFactory = new LongHashMap<>();
	private final FastLock writingDataFactoryLock = new FastLock();
	private volatile @Nullable LongHashMap<MethodHandle> readingDataFactory;
	private final ConcurrentHashMap<Class<?>, MethodHandle> registeredClasses = new ConcurrentHashMap<>();

	public static long typeId(Class<? extends TypedSerializable> cls) {
		if (cls == EmptyBean.Data.class)
			return EmptyBean.Data.TYPEID;
		return invoke(Reflect.getDefaultConstructor(cls)).typeId();
	}

	/**
	 * 手动加载所有类路径以classPrefix前缀的全类名
	 *
	 * @param initClasses 是否初始化类
	 * @return 本次加载数量
	 */
	public static int loadAllClasses(String classPrefix, boolean initClasses) {
		var timeBegin = System.nanoTime();
		int n = 0;
		allMapWriteLock.lock();
		try {
			for (var cn : Reflect.collectAllClassNames(null)) {
				if (cn.startsWith(classPrefix) && (initClasses ? loadClass(cn) : loadClassName(cn)))
					n++;
			}
		} finally {
			allMapWriteLock.unlock();
		}
		logger.info("loaded {} {} for prefix '{}' ({} ms)",
				n, initClasses ? "classes" : "class names", classPrefix, (System.nanoTime() - timeBegin) / 1_000_000);
		return n;
	}

	public static int loadClassesFromPath(String path, boolean initClasses) {
		var timeBegin = System.nanoTime();
		int n = 0;
		allMapWriteLock.lock();
		try {
			for (var cn : Reflect.collectClassNamesFromPath(path)) {
				if (initClasses ? loadClass(cn) : loadClassName(cn))
					n++;
			}
		} finally {
			allMapWriteLock.unlock();
		}
		logger.info("loaded {} {} from path '{}' ({} ms)",
				n, initClasses ? "classes" : "class names", path, (System.nanoTime() - timeBegin) / 1_000_000);
		return n;
	}

	public static int loadClassesFromJar(String jarFile, boolean initClasses) throws IOException {
		var timeBegin = System.nanoTime();
		int n = 0;
		allMapWriteLock.lock();
		try {
			for (var cn : Reflect.collectClassNamesFromJar(jarFile)) {
				if (initClasses ? loadClass(cn) : loadClassName(cn))
					n++;
			}
		} finally {
			allMapWriteLock.unlock();
		}
		logger.info("loaded {} {} from jar '{}' ({} ms)",
				n, initClasses ? "classes" : "class names", jarFile, (System.nanoTime() - timeBegin) / 1_000_000);
		return n;
	}

	private static boolean loadClass(String className) {
		try {
			var cls = Class.forName(className);
			if (cls.isInterface() || Modifier.isAbstract(cls.getModifiers()) || cls.isAnonymousClass()
					|| !TypedSerializable.class.isAssignableFrom(cls)
					|| DynamicBean.class.isAssignableFrom(cls)
					|| DynamicData.class.isAssignableFrom(cls))
				return false;
			TypedSerializable instance = cls == EmptyBean.Data.class
					? EmptyBean.Data.instance
					: (TypedSerializable)cls.getConstructor().newInstance();
			long typeId = instance.typeId();
			Object oldObj = switch (instance) {
			case Bean ignored -> allClassNameMap.put(typeId, cls);
			case Data ignored -> allDataClassNameMap.put(typeId, cls);
			};
			if (oldObj != null && (oldObj instanceof String ? !oldObj.equals(className) : oldObj != cls)) {
				throw new AssertionError("duplicate typeId=" + typeId
						+ " for '" + oldObj + "' and '" + className + '\'');
			}
			return !(oldObj instanceof Class);
		} catch (Exception | LinkageError e) {
			logger.warn("load class failed: '{}'", className, e);
		}
		return false;
	}

	private static boolean loadClassName(String className) {
		long typeId;
		LongHashMap<Object> classNameMap;
		if (className.endsWith("$Data")) {
			typeId = StableHash.hash64(className.substring(0, className.length() - 5));
			classNameMap = allDataClassNameMap;
		} else {
			typeId = StableHash.hash64(className);
			classNameMap = allClassNameMap;
		}
		var oldObj = classNameMap.put(typeId, className);
		if (oldObj != null) {
			var oldCn = oldObj instanceof Class ? ((Class<?>)oldObj).getName() : (String)oldObj;
			if (!oldCn.equals(className)) {
				throw new AssertionError("duplicate typeId=" + typeId
						+ " for '" + oldCn + "' and '" + className + '\'');
			}
			if (oldObj instanceof Class) {
				classNameMap.put(typeId, oldObj);
				return false;
			}
		}
		return true;
	}

	/**
	 * 获取指定typeId的Bean类,如果之前未用loadClasses加载过,会自动加载所有类路径中的所有类(不初始化类)
	 */
	@SuppressWarnings("unchecked")
	public static @Nullable Class<? extends Bean> findClass(long typeId) {
		allMapReadLock.lock();
		try {
			var obj = allClassNameMap.get(typeId);
			if (obj instanceof Class)
				return (Class<? extends Bean>)obj;
			if (obj == null && !allClassNameMap.isEmpty())
				return null;
		} finally {
			allMapReadLock.unlock();
		}

		allMapWriteLock.lock();
		try {
			if (allClassNameMap.isEmpty())
				loadAllClasses("", false);
			var obj = allClassNameMap.get(typeId);
			if (obj instanceof Class)
				return (Class<? extends Bean>)obj;
			if (obj instanceof String) {
				try {
					var cls = Class.forName((String)obj);
					if (Bean.class.isAssignableFrom(cls))
						allClassNameMap.put(typeId, cls);
					else {
						allClassNameMap.remove(typeId);
						cls = null;
					}
					return (Class<? extends Bean>)cls;
				} catch (ClassNotFoundException | NoClassDefFoundError e) {
					throw new IllegalStateException("load class failed: '" + obj + '\'', e);
				}
			}
		} finally {
			allMapWriteLock.unlock();
		}
		return null;
	}

	/**
	 * 获取指定typeId的Data类,如果之前未用loadClasses加载过,会自动加载所有类路径中的所有类(不初始化类)
	 */
	@SuppressWarnings("unchecked")
	public static @Nullable Class<? extends Data> findDataClass(long typeId) {
		allMapReadLock.lock();
		try {
			var obj = allDataClassNameMap.get(typeId);
			if (obj instanceof Class)
				return (Class<? extends Data>)obj;
			if (obj == null && !allDataClassNameMap.isEmpty())
				return null;
		} finally {
			allMapReadLock.unlock();
		}

		allMapWriteLock.lock();
		try {
			if (allDataClassNameMap.isEmpty())
				loadAllClasses("", false);
			var obj = allDataClassNameMap.get(typeId);
			if (obj instanceof Class)
				return (Class<? extends Data>)obj;
			if (obj instanceof String) {
				try {
					var cls = Class.forName((String)obj);
					if (Data.class.isAssignableFrom(cls))
						allDataClassNameMap.put(typeId, cls);
					else {
						allDataClassNameMap.remove(typeId);
						cls = null;
					}
					return (Class<? extends Data>)cls;
				} catch (ClassNotFoundException | NoClassDefFoundError e) {
					throw new IllegalStateException("load class failed: '" + obj + '\'', e);
				}
			}
		} finally {
			allMapWriteLock.unlock();
		}
		return null;
	}

	@SuppressWarnings("unchecked")
	public static <T extends TypedSerializable> T invoke(MethodHandle methodHandle) {
		try {
			return (T)methodHandle.invoke();
		} catch (Throwable e) { // MethodHandle.invoke
			throw Task.forceThrow(e);
		}
	}

	public MethodHandle register(Class<? extends TypedSerializable> cls) {
		if (cls == EmptyBean.Data.class)
			return EMPTY_DATA_FACTORY;
		var ctor = registeredClasses.get(cls);
		if (ctor != null)
			return ctor;
		ctor = Reflect.getDefaultConstructor(cls);
		return register(invoke(ctor), ctor);
	}

	public MethodHandle register(TypedSerializable s) {
		var cls = s.getClass();
		if (cls == EmptyBean.Data.class)
			return EMPTY_DATA_FACTORY;
		var ctor = registeredClasses.get(cls);
		if (ctor != null)
			return ctor;
		ctor = Reflect.getDefaultConstructor(cls);
		return register(s, ctor);
	}

	private MethodHandle register(TypedSerializable s, MethodHandle ctor) {
		switch (s) {
		case Bean bean -> registerBean(bean.getClass(), bean.typeId(), ctor);
		case Data data -> registerData(data.getClass(), data.typeId(), ctor);
		}
		return ctor;
	}

	private void registerBean(Class<? extends Bean> cls, long typeId, MethodHandle ctor) {
		writingBeanFactoryLock.lock();
		try {
			var oldCtor = writingBeanFactory.put(typeId, ctor);
			if (oldCtor != ctor) {
				if (oldCtor != null && oldCtor.type().returnType() != cls) {
					logger.warn("overwrite bean factory for typeId={}, class={}=>{}",
							typeId, oldCtor.type().returnType().getName(), cls.getName());
				}
				readingBeanFactory = null;
				registeredClasses.put(cls, ctor);
			}
		} finally {
			writingBeanFactoryLock.unlock();
		}
	}

	private void registerData(Class<? extends Data> cls, long typeId, MethodHandle ctor) {
		writingDataFactoryLock.lock();
		try {
			var oldCtor = writingDataFactory.put(typeId, ctor);
			if (oldCtor != ctor) {
				if (oldCtor != null && oldCtor.type().returnType() != cls) {
					logger.warn("overwrite data factory for typeId={}, class={}=>{}",
							typeId, oldCtor.type().returnType().getName(), cls.getName());
				}
				readingDataFactory = null;
				registeredClasses.put(cls, ctor);
			}
		} finally {
			writingDataFactoryLock.unlock();
		}
	}

	public static long getSpecialTypeIdFromBean(TypedSerializable s) {
		return s.typeId();
	}

	public Bean createBeanFromSpecialTypeId(long typeId) {
		if (typeId == EmptyBean.TYPEID)
			return new EmptyBean();
		try {
			var factory = readingBeanFactory;
			if (factory == null) {
				writingBeanFactoryLock.lock();
				try {
					factory = readingBeanFactory;
					if (factory == null)
						readingBeanFactory = factory = writingBeanFactory.clone();
				} finally {
					writingBeanFactoryLock.unlock();
				}
			}
			var ctor = factory.get(typeId);
			if (ctor != null)
				return (Bean)ctor.invoke();
			// 快照未命中时可能与并发 register 竞态，加锁刷新快照并在 writing 表复查后再走 findClass。
			writingBeanFactoryLock.lock();
			try {
				if (readingBeanFactory == null)
					readingBeanFactory = writingBeanFactory.clone();
				ctor = writingBeanFactory.get(typeId);
			} finally {
				writingBeanFactoryLock.unlock();
			}
			if (ctor != null)
				return (Bean)ctor.invoke();
			var cls = findClass(typeId);
			if (cls == null)
				throw new UnsupportedOperationException("unknown bean typeId=" + typeId);
			ctor = Reflect.getDefaultConstructor(cls);
			var bean = (Bean)ctor.invoke();
			var beanTypeId = bean.typeId();
			if (beanTypeId != typeId)
				throw new UnsupportedOperationException("unmatched bean typeId: " + beanTypeId + " != " + typeId);
			registerBean(cls, beanTypeId, ctor);
			return bean;
		} catch (Throwable e) { // MethodHandle.invoke
			throw Task.forceThrow(e);
		}
	}

	public Data createDataFromSpecialTypeId(long typeId) {
		if (typeId == EmptyBean.Data.TYPEID)
			return EmptyBean.Data.instance;
		try {
			var factory = readingDataFactory;
			if (factory == null) {
				writingDataFactoryLock.lock();
				try {
					factory = readingDataFactory;
					if (factory == null)
						readingDataFactory = factory = writingDataFactory.clone();
				} finally {
					writingDataFactoryLock.unlock();
				}
			}
			var ctor = factory.get(typeId);
			if (ctor != null)
				return (Data)ctor.invoke();
			// 快照未命中时加锁刷新并在 writing 表复查，避免与并发 register 竞态。
			writingDataFactoryLock.lock();
			try {
				if (readingDataFactory == null)
					readingDataFactory = writingDataFactory.clone();
				ctor = writingDataFactory.get(typeId);
			} finally {
				writingDataFactoryLock.unlock();
			}
			if (ctor != null)
				return (Data)ctor.invoke();
			var cls = findDataClass(typeId);
			if (cls == null)
				throw new UnsupportedOperationException("unknown data typeId=" + typeId);
			ctor = Reflect.getDefaultConstructor(cls);
			var data = (Data)ctor.invoke();
			var dataTypeId = data.typeId();
			if (dataTypeId != typeId)
				throw new UnsupportedOperationException("unmatched data typeId: " + dataTypeId + " != " + typeId);
			registerData(cls, dataTypeId, ctor);
			return data;
		} catch (Throwable e) { // MethodHandle.invoke
			throw Task.forceThrow(e);
		}
	}

	public static ByteBuffer toByteBuffer(TypedSerializable s, @Nullable ByteBuffer bb) {
		int preAllocSize = ByteBuffer.clampPreAllocSize(s.preAllocSize());
		int alloc = ByteBuffer.clampPreAllocSize(8L + preAllocSize);
		if (bb == null)
			bb = ByteBuffer.Allocate(alloc);
		else
			bb.EnsureWrite(alloc);
		bb.WriteLong8(s.typeId());
		int oldIndex = bb.WriteIndex;
		s.encode(bb);
		int size = bb.WriteIndex - oldIndex;
		s.preAllocSize(size);
		return bb;
	}

	public static Binary toBinary(TypedSerializable s) {
		int preAllocSize = ByteBuffer.clampPreAllocSize(s.preAllocSize());
		var bb = ByteBuffer.Allocate(ByteBuffer.clampPreAllocSize(8L + preAllocSize));
		bb.WriteLong8(s.typeId());
		s.encode(bb);
		int size = bb.WriteIndex - 8;
		s.preAllocSize(size);
		return new Binary(bb);
	}

	public Bean toBean(ByteBuffer bb) {
		var typeId = bb.ReadLong8();
		var bean = createBeanFromSpecialTypeId(typeId);
		bean.decode(bb);
		return bean;
	}

	public Bean toBean(Binary b) {
		return toBean(b.Wrap());
	}

	public Data toData(ByteBuffer bb) {
		var typeId = bb.ReadLong8();
		var data = createDataFromSpecialTypeId(typeId);
		data.decode(bb);
		return data;
	}

	public Data toData(Binary b) {
		return toData(b.Wrap());
	}
}
