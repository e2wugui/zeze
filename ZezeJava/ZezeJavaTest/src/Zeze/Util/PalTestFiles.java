package Zeze.Util;

import java.util.concurrent.ConcurrentHashMap;

// PAL 将文件缓存到进程退出，没有公共关闭接口。仅移除本次临时目录中的计数器。
public final class PalTestFiles {
	private PalTestFiles() {
	}

	@SuppressWarnings("unchecked")
	public static void closePal(String name) throws Exception {
		var filesField = PersistentAtomicLong.class.getDeclaredField("allocFiles");
		filesField.setAccessible(true);
		var files = (ConcurrentHashMap<String, PersistentAtomicLong.FileWithLock>)filesField.get(null);
		var file = files.remove(name + ".zeze.pal");
		if (file != null)
			file.close();
		var palsField = PersistentAtomicLong.class.getDeclaredField("pals");
		palsField.setAccessible(true);
		((ConcurrentHashMap<String, PersistentAtomicLong>)palsField.get(null)).remove(name);
	}
}
