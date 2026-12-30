package Zeze.Metadata;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Metadata.DynamicRegistry.Binding;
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
				new Binding(second, BValue.SCHEMA), new Binding(first, BSimple.SCHEMA), new Binding(first, other))));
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
}
