package Zeze.Util;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Enumeration;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import Zeze.Serialize.ByteBuffer;
import com.sun.tools.attach.VirtualMachine;
import org.jspecify.annotations.Nullable;

/**
 * 基于 Java Agent ({@link Instrumentation}) 的运行时类热更新工具。
 * <p>
 * MANIFEST.MF 需声明 {@code Premain-Class/Agent-Class: Zeze.Util.ClassReloader} 与
 * {@code Can-Redefine-Classes: true}（运行参数 {@code -javaagent:zeze.jar}）；
 * 注意 javac 与 Eclipse 编译器产物可能不兼容。
 */
public final class ClassReloader {
	private static volatile @Nullable Instrumentation inst;
	private static int loadAgentCount;

	private ClassReloader() {
	}

	/** Java Agent 入口(通过Premain-Class) */
	public static void premain(@SuppressWarnings("unused") String args, Instrumentation inst) {
		ClassReloader.inst = inst;
	}

	/** Java Agent 入口(通过Agent-Class) */
	public static void agentmain(String args, Instrumentation inst) {
		premain(args, inst);
	}

	public static void main(String[] args) {
		System.err.println("start agent: " + System.getProperty("java.version") + ' ' + Arrays.toString(args));
		if (args.length != 2) {
			System.exit(-1);
			return;
		}
		try {
			VirtualMachine vm = VirtualMachine.attach(args[0]);
			vm.loadAgent(args[1], null);
			vm.detach();
		} catch (Throwable e) {
			//noinspection CallToPrintStackTrace
			e.printStackTrace();
			System.exit(-2);
		}
	}

	public static Instrumentation getInst() {
		Instrumentation current = inst;
		return current != null ? current : loadAgent();
	}

	static synchronized int getLoadAgentCount() {
		return loadAgentCount;
	}

	private static synchronized Instrumentation loadAgent() {
		Instrumentation current = inst;
		if (current != null)
			return current;
		loadAgentCount++;
		File agentJar = null;
		Process proc = null;
		try {
			String fullClassName = ClassReloader.class.getName();
			agentJar = File.createTempFile("agent", ".jar");
			agentJar.deleteOnExit();
			Manifest manifest = new Manifest();
			Attributes attrs = manifest.getMainAttributes();
			attrs.put(Attributes.Name.MANIFEST_VERSION, "1.0");
			attrs.put(new Attributes.Name("Agent-Class"), fullClassName);
			attrs.put(new Attributes.Name("Premain-Class"), fullClassName);
			attrs.put(new Attributes.Name("Can-Redefine-Classes"), "true");
			attrs.put(new Attributes.Name("Can-Retransform-Classes"), "true");
			try (JarOutputStream jos = new JarOutputStream(new FileOutputStream(agentJar), manifest)) {
				String classFileName = fullClassName.replace('.', '/') + ".class";
				jos.putNextEntry(new JarEntry(classFileName));
				try (InputStream in = ClassReloader.class.getClassLoader().getResourceAsStream(classFileName)) {
					assert in != null;
					jos.write(in.readAllBytes());
				}
				jos.closeEntry();
			}
			String path = agentJar.getAbsolutePath();
			String nameOfRunningVM = ManagementFactory.getRuntimeMXBean().getName();
			String pid = nameOfRunningVM.substring(0, nameOfRunningVM.indexOf('@'));
			String javaHome = System.getProperty("java.home");
			Path javaExe = Path.of(javaHome, "bin", "java.exe");
			String javaBin = (Files.isRegularFile(javaExe) ? javaExe : Path.of(javaHome, "bin", "java")).toString();
			proc = new ProcessBuilder(javaBin, "-Djdk.attach.compat=true", "-cp", path, fullClassName, pid, path)
					.redirectErrorStream(true)
					.start();
			String encoding = System.getProperty("sun.jnu.encoding");
			Charset charset = encoding != null ? Charset.forName(encoding) : Charset.defaultCharset();
			String output;
			try (InputStream in = proc.getInputStream()) {
				output = new String(in.readAllBytes(), charset);
			}
			int r = proc.waitFor();
			if (r != 0)
				throw new IllegalStateException("loadAgent process = " + r + '\n' + output);
			System.out.println(output);
		} catch (Exception e) {
			throw Task.forceThrow(e);
		} finally {
			if (proc != null && proc.isAlive())
				proc.destroyForcibly();
			if (agentJar != null)
				//noinspection ResultOfMethodCallIgnored
				agentJar.delete();
		}
		var instrumentation = inst;
		if (instrumentation == null)
			throw new IllegalStateException("Instrumentation is not initialized");
		return instrumentation;
	}

	/** 从class数据里获取完整类名 */
	@SuppressWarnings("ResultOfMethodCallIgnored")
	public static String getClassPathFromData(byte [] classData) throws IOException {
		DataInputStream dis = new DataInputStream(new ByteArrayInputStream(classData));
		dis.readLong(); // 跳过 magic(4) 和 version(4)
		int constCount = dis.readUnsignedShort() - 1;
		int[] classes = new int[constCount];
		String[] strings = new String[constCount];
		for (int i = 0; i < constCount; i++) {
			int t = dis.read();
			switch (t) {
			case 1: // CONSTANT_Utf8
				strings[i] = dis.readUTF();
				break;
			case 7: // CONSTANT_Class
				classes[i] = dis.readUnsignedShort();
				break;
			//noinspection DefaultNotLastCaseInSwitch
			default: // others(3,4,9,10,11,12,17,18) (4 bytes)
				dis.read();
				//noinspection fallthrough
			case 15: // CONSTANT_MethodHandle
				dis.read();
				//noinspection fallthrough
			case 8: // CONSTANT_String
			case 16: // CONSTANT_MethodType
			case 19: // CONSTANT_Module
			case 20: // CONSTANT_Package
				dis.read();
				dis.read();
				break;
			case 5: // CONSTANT_Long
			case 6: // CONSTANT_Double
				dis.readLong();
				i++;
				break;
			}
		}
		dis.read(); // 跳过访问标志
		dis.read();
		return strings[classes[dis.readUnsignedShort() - 1] - 1].replace('/', '.');
	}

	private static Class<?> findClassToReload(String name, @Nullable ClassLoader classLoader)
			throws ClassNotFoundException {
		// 查找重定义目标不应触发旧版静态初始化；未初始化的类首次使用时应执行新版初始化器。
		return Class.forName(name, false, classLoader != null ? classLoader : ClassReloader.class.getClassLoader());
	}

	/** 热更一个class数据 */
	public static void reloadClass(byte [] classData, @Nullable ClassLoader classLoader) throws Exception {
		String fullClassName = getClassPathFromData(classData);
		Class<?> cls = findClassToReload(fullClassName, classLoader);
		getInst().redefineClasses(new ClassDefinition(cls, classData));
	}

	/** 批量热更多个class数据 */
	public static void reloadClasses(Collection<byte[]> classDatas, @Nullable ClassLoader classLoader)
			throws Exception {
		int i = 0, n = classDatas.size();
		ClassDefinition[] clsDefs = new ClassDefinition[n];
		for (byte[] classData : classDatas) {
			String fullClassName = getClassPathFromData(classData);
			Class<?> cls = findClassToReload(fullClassName, classLoader);
			clsDefs[i++] = new ClassDefinition(cls, classData);
		}
		getInst().redefineClasses(clsDefs);
	}

	/**
	 * @param zipFile 指定zip/jar文件,热更里面所有的class文件
	 * @return 批量热更的class数量
	 */
	public static int reloadClasses(ZipFile zipFile) throws Exception {
		return reloadClasses(zipFile, null, null);
	}

	/**
	 * @param zipFile     指定zip/jar文件,热更里面所有的class文件
	 * @param classLoader 如果不为null,则会对比classLoader里的class文件,如果一致则忽略热更
	 * @param log         如果不为null,则会追加热更的class文件名
	 * @return 批量热更的class数量
	 */
	public static int reloadClasses(ZipFile zipFile, @Nullable ClassLoader classLoader,
									@Nullable Appendable log) throws Exception {
		ArrayList<byte[]> classDatas = new ArrayList<>();
		ByteBuffer buf0 = ByteBuffer.Allocate(), buf1 = ByteBuffer.Allocate();
		for (Enumeration<? extends ZipEntry> zipEnum = zipFile.entries(); zipEnum.hasMoreElements(); ) {
			ZipEntry ze = zipEnum.nextElement();
			String name;
			if (ze.isDirectory() || !(name = ze.getName()).endsWith(".class"))
				continue;
			buf1.Reset();
			try (InputStream is = zipFile.getInputStream(ze)) {
				buf1.readStream(is);
			}
			if (buf1.isEmpty())
				continue;
			if (classLoader != null) {
				try (InputStream is = classLoader.getResourceAsStream(name)) {
					if (is != null) {
						buf0.Reset();
						buf0.readStream(is);
						if (buf0.equals(buf1))
							continue;
					}
				}
			}
			if (log != null)
				log.append(name).append('\n');
			classDatas.add(buf1.Copy());
		}
		reloadClasses(classDatas, classLoader);
		return classDatas.size();
	}
}
