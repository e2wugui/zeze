package Zeze.Netty;

import java.util.concurrent.TimeUnit;
import io.netty.util.concurrent.Future;

/**
 * 单事件循环的独立测试环境。调用方先完成回调断言并关闭服务，再调用继承的 Netty.close()。
 * 此时无需等待外部继续提交任务，仍由 shutdownGracefully 排空队列，close 同步等待线程终止。
 * 验证默认关闭策略的用例直接使用 Netty。
 */
public final class FixtureNetty extends Netty {
	public FixtureNetty() {
		super(1);
	}

	@Override
	public Future<?> closeAsync() {
		return getEventLoopGroup().shutdownGracefully(0, 15, TimeUnit.SECONDS);
	}
}
