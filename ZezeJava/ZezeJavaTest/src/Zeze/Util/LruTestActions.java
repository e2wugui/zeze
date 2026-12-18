package Zeze.Util;

// 生产定时轮转无公开触发入口。显式推进测试中的热点代际，不依赖墙钟。
final class LruTestActions {
	private LruTestActions() {
	}

	static void invokeNewLruHot(ConcurrentLruLike<?, ?> lru) throws Exception {
		var m = ConcurrentLruLike.class.getDeclaredMethod("newLruHot");
		m.setAccessible(true);
		m.invoke(lru);
	}

	static void invokeCleanNow(ConcurrentLruLike<?, ?> lru) throws Exception {
		var m = ConcurrentLruLike.class.getDeclaredMethod("cleanNow");
		m.setAccessible(true);
		m.invoke(lru);
	}
}
