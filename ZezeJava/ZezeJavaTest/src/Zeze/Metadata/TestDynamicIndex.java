package Zeze.Metadata;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Metadata.Schema.Extension;
import demo.Module1.BOnlyData;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestDynamicIndex {
	@Test
	public void failedBatchLeavesStaticAndPublishedIndexesIntact() {
		var schema = Schema.dynamicBeanOnly("batch").extensible().build();
		var first = new DynamicRegistry(schema);
		var second = new DynamicRegistry(schema);
		first.register(BValue.SCHEMA);
		var other = Schema.bean(BSimple.class, BSimple.TYPEID, BSimple::new).build();
		// 两个工厂都有效，直到构建同一批索引时才发现 typeId 冲突。
		assertThrows(IllegalStateException.class, () -> DynamicRegistry.registerExtensions(List.of(
				new Extension(second, BValue.SCHEMA), new Extension(first, BSimple.SCHEMA), new Extension(first, other))));
		assertInstanceOf(BValue.class, first.require(BValue.TYPEID));
		assertNull(first.create(BSimple.TYPEID));
		assertNull(second.create(BValue.TYPEID));
		assertNull(schema.staticIndex().find(BValue.TYPEID));
	}

	@Test
	public void concurrentExtensionsPreserveStaticIndexAndBothRegistrations() throws Exception {
		var schema = Schema.dynamicBeanOnly("concurrent").extensible().build();
		var registry = new DynamicRegistry(schema);
		var original = schema.staticIndex();
		var started = new CompletableFuture<Void>();
		var resume = new CompletableFuture<Void>();
		var candidate = Schema.bean(BSimple.class, BSimple.TYPEID, () -> {
			started.complete(null);
			resume.orTimeout(10, TimeUnit.SECONDS).join();
			return new BSimple();
		}).build();
		try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
			var first = pool.submit(() -> registry.register(candidate));
			try {
				started.get(10, TimeUnit.SECONDS);
				registry.register(BValue.SCHEMA);
				assertNull(registry.create(BSimple.TYPEID));
				assertEquals(BValue.TYPEID, registry.id(registry.require(BValue.TYPEID)));
			} finally {
				resume.complete(null);
			}
			first.get(10, TimeUnit.SECONDS);
		}
		assertSame(original, schema.staticIndex());
		assertNull(original.find(BSimple.TYPEID));
		assertNull(original.find(BValue.TYPEID));
		assertInstanceOf(BSimple.class, registry.require(BSimple.TYPEID));
		assertInstanceOf(BValue.class, registry.require(BValue.TYPEID));
	}

	@Test
	public void beanOnlyAndDataOnlyRegistriesEnforceDynamicKind() {
		var beanOnly = new DynamicRegistry(Schema.dynamicBeanOnly("beanOnly")
				.candidate(BValue.TYPEID, BValue.class).build());
		assertInstanceOf(BValue.class, beanOnly.require(BValue.TYPEID));
		assertEquals(BValue.TYPEID, beanOnly.id(new BValue()));
		assertNull(beanOnly.createData(BValue.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> beanOnly.requireData(BValue.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> beanOnly.id(new BValue.Data()));

		var dataOnly = new DynamicRegistry(Schema.dynamicDataOnly("dataOnly")
				.candidate(BValue.TYPEID, BValue.class).build());
		assertInstanceOf(BValue.Data.class, dataOnly.requireData(BValue.TYPEID));
		assertEquals(BValue.TYPEID, dataOnly.id(new BValue.Data()));
		assertNull(dataOnly.create(BValue.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> dataOnly.require(BValue.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> dataOnly.requireClassName(BValue.class.getName()));
		assertThrows(IllegalArgumentException.class, () -> dataOnly.id(new BValue()));
	}

	@Test
	public void extensionValidationChecksKindBeforeFactoryAndDeduplicatesBatch() {
		var beanOnly = new DynamicRegistry(Schema.dynamicBeanOnly("openBeanOnly").extensible().build());
		var dataFactoryCalls = new AtomicInteger();
		var badDataOnly = Schema.dataBean(BOnlyData.class, BOnlyData.TYPEID, () -> {
			dataFactoryCalls.incrementAndGet();
			return new BOnlyData();
		}).build();
		assertThrows(IllegalArgumentException.class, () -> beanOnly.register(badDataOnly));
		assertEquals(0, dataFactoryCalls.get());
		assertThrows(IllegalArgumentException.class, () -> beanOnly.register(Schema.key(BValue.class).build()));

		var beanFactoryCalls = new AtomicInteger();
		var candidate = Schema.bean(BSimple.class, BSimple.TYPEID, () -> {
			beanFactoryCalls.incrementAndGet();
			return new BSimple();
		}, BSimple.Data.class, () -> {
			dataFactoryCalls.incrementAndGet();
			return new BSimple.Data();
		}).build();
		DynamicRegistry.registerExtensions(List.of(new Extension(beanOnly, candidate), new Extension(beanOnly, candidate)));
		assertEquals(1, beanFactoryCalls.get());
		assertEquals(0, dataFactoryCalls.get());
		assertNull(beanOnly.createData(BSimple.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> beanOnly.id(new BSimple.Data()));
	}
}
