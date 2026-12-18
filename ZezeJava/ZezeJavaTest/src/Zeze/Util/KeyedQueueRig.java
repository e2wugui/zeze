package Zeze.Util;

final class KeyedQueueRig extends TaskOneByOneBase {
	private final TaskOneByOneQueue[] queues;

	KeyedQueueRig(TaskOneByOneQueue... queues) {
		this.queues = queues;
	}

	@Override
	protected TaskOneByOneQueue getAndLockQueue(Object key) {
		var q = queues[(int)(long)(Long)key % queues.length];
		q.lock();
		return q;
	}

	/** 模拟submit入口抛ISE（池未初始化/停机窗口poolOrThrow形态）：任务未入队，
	 * 无回滚自补偿，barrier补偿全靠executeCyclicBarrier的失败处理。 */
	static final class SubmitThrowQueue extends TaskOneByOneQueue {
		final IllegalStateException failure;

		SubmitThrowQueue(IllegalStateException failure) {
			super(Runnable::run);
			this.failure = failure;
		}

		@Override
		public Runnable submit(Task task) {
			throw failure;
		}
	}
}
