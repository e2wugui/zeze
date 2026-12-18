package Zeze.Util;

import harness.Fast;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Util.NoopCounter;
import Zeze.Util.PerfCounter;
import Zeze.Util.PrometheusCounter;
import Zeze.Util.ZezeCounter;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import io.prometheus.metrics.model.snapshots.CounterSnapshot;
import io.prometheus.metrics.model.snapshots.HistogramSnapshot;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * ZezeCounter 契约测试：PerfCounter / PrometheusCounter / NoopCounter 三个实现跑同一套调用，
 * 保证"实现可插拔"的承诺有机器背书。共同要求是不抛异常，PerfCounter侧额外校验可观察输出。
 */
@Fast
public class TestZezeCounterContract {
	private static final AtomicInteger seq = new AtomicInteger();

	/** Prometheus指标挂在进程级defaultRegistry上，整个JVM只允许创建一个实例。 */
	private static final PrometheusCounter prometheus = new PrometheusCounter();

	private static String uniqueName(String prefix) {
		return prefix + "_contract_" + seq.incrementAndGet();
	}

	/** 三个实现共用的行为契约，返回allocCounter使用的名字。 */
	private static String runContract(ZezeCounter c) {
		var counterName = uniqueName("count");
		var counter = c.allocCounter(counterName);
		counter.increment();
		counter.inc(41);

		var labeled = c.allocLabeledCounterCreator(uniqueName("labeled"), "op");
		labeled.labelValues("a").inc(2);
		labeled.labelValues("b").increment();

		var observer = c.allocRunTimeObserverCreator(uniqueName("observe"), "op");
		observer.labelValues("x").observe(1_000_000);

		c.getRunTimeObserver("ContractRunKey").observe(2_000_000);
		c.getRunTimeObserver("ContractTask").observe(3_000_000);
		c.getRunTimeObserver(TestZezeCounterContract.class.getName()).observe(4_000_000); // 类名由调用方解析

		var proc = c.allocProcedureCounter("ContractProc");
		proc.start();
		proc.end(0, 1_000_000);
		proc.end(1, 2_000_000);
		proc.redo();
		proc.redoAndReleaseLock();

		for (var metric : ZezeCounter.TableMetric.values())
			c.tableCounter(0x1234, metric).increment();

		c.addRecvSizeTime(0x100, null, 64, 1_000_000);
		c.addRecvDispatchTime(0x100, 1_000);
		c.addSendSize(0x100, 64);
		var capProc = c.allocProcedureCounter("ContractCapProc");
		for (var rc = 0; rc < 30; rc++) // 30个码，默认封顶20
			capProc.end(1_000 + rc, 1_000_000);
		return counterName;
	}

	@Test
	public void testPerfCounterContract() {
		var c = new PerfCounter();
		var counterName = runContract(c);
		var log = c.getLogAndReset();
		Assertions.assertTrue(log.contains("ContractProc"), "procedure section");
		Assertions.assertTrue(log.contains("ContractTask"), "run section");
		Assertions.assertTrue(log.contains("Zeze.Util.TestZezeCounterContract"), "class name recorded");
		Assertions.assertTrue(log.contains("ContractRunKey"), "run observer");
		Assertions.assertTrue(log.contains("[table: 1]"), "table section");
		Assertions.assertTrue(log.contains(counterName + ": 42"), "count value 1+41");

		// Snapshot：收集即发布，结构化数据与formattedLog一致
		var snap = c.getLastSnapshot();
		Assertions.assertEquals(Map.of(0L, 1L, 1L, 1L), snap.procedureResults().get("ContractProc"));
		Assertions.assertEquals(1L, snap.tableResults().get("4660").get("cacheGet"), "0x1234=4660");
		Assertions.assertFalse(snap.formattedLog().isEmpty());

		// result_code基数封顶：30个码只保留前20个
		var capped = c.getLastSnapshot().procedureResults().get("ContractCapProc");
		Assertions.assertEquals(20, capped.size(), "result code capped");

		// 空窗口：条目保留（供名称列表），计数清零
		var empty = c.snapshotAndReset();
		Assertions.assertTrue(empty.procedureResults().get("ContractProc").isEmpty());
		Assertions.assertNotNull(empty.tableResults().get("4660"));
	}

	@Test
	public void testPrometheusCounterContract() {
		var counterName = runContract(prometheus);
		Assertions.assertSame(ZezeCounter.Snapshot.EMPTY, prometheus.snapshotAndReset());
		Assertions.assertSame(ZezeCounter.Snapshot.EMPTY, prometheus.getLastSnapshot());
		var names = new StringBuilder();
		for (var snapshot : PrometheusRegistry.defaultRegistry.scrape())
			names.append(snapshot.getMetadata().getName()).append('\n');
		var scrape = names.toString();
		Assertions.assertTrue(scrape.contains(counterName), "custom counter registered");
		Assertions.assertTrue(scrape.contains("procedure_completed"), "procedure metric");
		Assertions.assertTrue(scrape.contains("protocol_recv_bytes"), "protocol metric");
		Assertions.assertTrue(scrape.contains("database_table_operation"), "table metric");
		Assertions.assertTrue(scrape.contains("task_duration_seconds"), "run-time observer 走 task_duration_seconds{task=...} 标签聚合");
		Assertions.assertTrue(scrape.contains("protocol_dispatch_seconds"), "dispatch metric");

		// result_code基数封顶：procedure_completed的标签值应包含other且不超过20+1个
		var codes = new java.util.HashMap<String, Double>();
		double total = 0;
		for (var snapshot : PrometheusRegistry.defaultRegistry.scrape()) {
			if (!(snapshot instanceof CounterSnapshot counter))
				continue;
			var name = counter.getMetadata().getName();
			for (var point : counter.getDataPoints()) {
				if (name.equals(counterName))
					total += point.getValue();
				if (name.equals("procedure_completed") && "ContractCapProc".equals(point.getLabels().get("procedure")))
					codes.put(point.getLabels().get("result_code"), point.getValue());
			}
		}
		Assertions.assertEquals(42.0, total);
		Assertions.assertEquals(21, codes.size());
		Assertions.assertEquals(10.0, codes.get("other"));
		for (int i = 0; i < 20; i++)
			Assertions.assertEquals(1.0, codes.get(Integer.toString(1000 + i)));
	}

	@Test
	public void testNoopCounterContract() {
		var counter = new NoopCounter();
		runContract(counter); // 全部无操作、不抛异常即通过
		Assertions.assertSame(ZezeCounter.Snapshot.EMPTY, counter.snapshotAndReset());
		Assertions.assertSame(ZezeCounter.Snapshot.EMPTY, counter.getLastSnapshot());
	}

	/**
	 * U4-F3（历史）：getRunTimeObserver 曾按逐键指标名注册，规范化非单射导致
	 * register() 抛异常打穿静态初始化路径，靠 sanitize 复合规范化+碰撞共享收口。
	 * 改标签形态（task_duration_seconds{task=...}）后指标名恒定、label 值无合法性约束，
	 * 该失败模式整体消失：任意键（含历史碰撞对）各自成为独立 label 值，注册与观测都不抛。
	 */
	@Test
	public void testGetRunTimeObserverLabeledForm() {
		var first = observations("Contract.Sanitize.Key");
		var second = observations("Contract-Sanitize-Key");
		var o1 = prometheus.getRunTimeObserver("Contract.Sanitize.Key");
		var o2 = prometheus.getRunTimeObserver("Contract-Sanitize-Key"); // 历史碰撞对
		var o3 = prometheus.getRunTimeObserver(TestZezeCounterContract.class.getName()); // 类名由调用方解析
		o1.observe(1_000_000);
		o2.observe(2_000_000);
		o3.observe(3_000_000);
		prometheus.getRunTimeObserver("Contract.Sanitize.Key").observe(4_000_000);
		Assertions.assertEquals(first + 2, observations("Contract.Sanitize.Key"));
		Assertions.assertEquals(second + 1, observations("Contract-Sanitize-Key"));
	}

	private static long observations(String task) {
		for (var snapshot : PrometheusRegistry.defaultRegistry.scrape()) {
			if (snapshot instanceof HistogramSnapshot histogram && histogram.getMetadata().getName().equals("task_duration_seconds")) {
				for (var point : histogram.getDataPoints()) {
					if (task.equals(point.getLabels().get("task")))
						return point.getCount();
				}
			}
		}
		return 0;
	}

	@Test
	public void testGlobalInstanceNotNull() {
		Assertions.assertNotNull(ZezeCounter.instance);
		// ENABLE随"真实实现是否存在"取值（instance不是NoopCounter时为true）
		Assertions.assertEquals(!(ZezeCounter.instance instanceof NoopCounter), ZezeCounter.ENABLE);
	}
}
