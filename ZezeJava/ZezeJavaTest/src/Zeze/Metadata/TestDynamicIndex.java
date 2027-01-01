package Zeze.Metadata;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import demo.Module1.BOnlyData;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
@harness.ForkedJvm(timeoutSeconds = 60)
public class TestDynamicIndex {
	@Test
	public void failedBatchLeavesStaticIndexesIntactAndAllowsRetry() {
		var first = Schema.dynamicBeanData("batch").extensible().build();
		var second = Schema.dynamicBeanOnly("second").extensible().build();
		var local = Schema.module().extend(first, BValue.SCHEMA).build();
		var declarations = Schema.module().include(local).build();
		var builder = Schema.builder().include(declarations).include(local);
		assertNull(first.create(BValue.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> Schema.builder().include(local)
				.extend(demo.Module1.ValuePayload.SCHEMA, BSimple.SCHEMA).build());
		var other = Schema.bean(BSimple.class, BSimple.TYPEID, BSimple::new).build();
		assertThrows(IllegalStateException.class, () -> Schema.builder().include(local)
				.extend(second, BSimple.SCHEMA, other).build());
		assertThrows(IllegalStateException.class, () -> Schema.builder().include(local)
				.extend(second, Schema.bean(BSimple.class, BValue.TYPEID, BSimple::new).build()).build());
		assertThrows(IllegalStateException.class, () -> Schema.builder().include(local)
				.extend(second, Schema.bean(BValue.class, BValue.TYPEID, BValue::new).build()).build());
		var withStatic = Schema.dynamicBeanOnly("static").extensible()
				.candidate(BSimple.TYPEID, BSimple.class).build();
		assertThrows(IllegalStateException.class, () -> Schema.builder().extend(withStatic, other).build());
		assertInstanceOf(BSimple.class, withStatic.require(BSimple.TYPEID));
		assertNull(first.create(BValue.TYPEID));
		assertNull(second.create(BSimple.TYPEID));
		builder.build();
		assertNull(second.create(BSimple.TYPEID));
		assertInstanceOf(BValue.class, first.require(BValue.TYPEID));
		assertInstanceOf(BValue.Data.class, first.requireData(BValue.TYPEID));
		assertInstanceOf(BValue.class, first.persistentIndex().create(BValue.TYPEID));
		assertThrows(IllegalStateException.class, builder::build);
		assertThrows(IllegalStateException.class, () -> Schema.builder().build());
	}

	public static final class InvalidModule {
		public static final String SCHEMA = "invalid";
	}

	@Test
	public void moduleLookupDistinguishesMissingAndMalformedDeclarations() {
		var builder = Schema.builder().modules(Object.class);
		assertThrows(IllegalStateException.class, () -> builder.modules(InvalidModule.class));
		builder.modules(demo.Game.AbstractModule.class, demo.Game.AbstractModule.class).build();
		assertInstanceOf(demo.Game.BTimerPayload.class,
				Zeze.Builtin.Timer.TimerCustomData.SCHEMA.require(demo.Game.BTimerPayload.TYPEID));
	}

	@Test
	public void openPersistenceRequiresExplicitLinks() throws Exception {
		var assembler = new SchemaAssembler();
		var nodes = new Zeze.Builtin.Timer.tNodes();
		assertThrows(IllegalStateException.class, () -> assembler.assemble(List.of(nodes)));
		var runtime = assembler.assembleRuntime(List.of(), 0);
		assertThrows(IllegalStateException.class, () -> runtime.openTable("nodes", Zeze.Builtin.Timer.tNodes.SCHEMA, p -> fail()));
		Schema.builder().build();
		runtime.openTable("nodes", Zeze.Builtin.Timer.tNodes.SCHEMA, p -> assertTrue(p.tables().containsKey("nodes")));
		assertFalse(assembler.assemble(List.of(nodes)).beans().containsKey("demo.Game.BTimerPayload"));
	}

	private static final class DuringLink {
		static final boolean checked = check();

		private static boolean check() {
			assertThrows(IllegalStateException.class, () -> Schema.builder().build());
			return true;
		}
	}

	@Test
	public void concurrentAndReentrantBuildsCannotPublish() throws Exception {
		var registry = Schema.dynamicBeanOnly("concurrent").extensible().build();
		var other = Schema.dynamicBeanOnly("other").extensible().build();
		assertNull(registry.create(BSimple.TYPEID));
		var calls = new AtomicInteger();
		var started = new CompletableFuture<Void>();
		var resume = new CompletableFuture<Void>();
		var candidate = Schema.bean(BSimple.class, BSimple.TYPEID, () -> {
			// 无论分组遍历顺序如何，第二个工厂执行时第一个索引都已构建。
			if (calls.incrementAndGet() == 2) {
				assertNull(other.create(BSimple.TYPEID));
				assertNull(registry.create(BSimple.TYPEID));
				assertThrows(IllegalStateException.class, () -> Schema.builder().build());
				started.complete(null);
				resume.orTimeout(10, TimeUnit.SECONDS).join();
			}
			return new BSimple();
		}).build();
		try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
			var first = pool.submit(() -> Schema.builder().extend(registry, candidate).extend(other, candidate).build());
			try {
				started.get(10, TimeUnit.SECONDS);
				assertNull(other.create(BSimple.TYPEID));
				assertThrows(IllegalStateException.class, other::persistentIndex);
				// 另一个线程在类初始化中重入 build，不能等待正在校验工厂的线程。
				assertTrue(pool.submit(() -> DuringLink.checked).get(5, TimeUnit.SECONDS));
				assertThrows(IllegalStateException.class, () -> Schema.builder().extend(registry, BValue.SCHEMA).build());
				assertNull(registry.create(BSimple.TYPEID));
				assertNull(registry.create(BValue.TYPEID));
			} finally {
				resume.complete(null);
			}
			first.get(10, TimeUnit.SECONDS);
		}
		assertInstanceOf(BSimple.class, other.require(BSimple.TYPEID));
		assertInstanceOf(BSimple.class, registry.require(BSimple.TYPEID));
		assertNull(registry.create(BValue.TYPEID));
	}

	@Test
	public void beanOnlyAndDataOnlyRegistriesEnforceDynamicKind() {
		var beanOnly = Schema.dynamicBeanOnly("beanOnly")
				.candidate(BValue.TYPEID, BValue.class).build();
		assertInstanceOf(BValue.class, beanOnly.require(BValue.TYPEID));
		assertEquals(BValue.TYPEID, beanOnly.id(new BValue()));
		assertNull(beanOnly.createData(BValue.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> beanOnly.requireData(BValue.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> beanOnly.id(new BValue.Data()));

		var dataOnly = Schema.dynamicDataOnly("dataOnly")
				.candidate(BValue.TYPEID, BValue.class).build();
		assertInstanceOf(BValue.Data.class, dataOnly.requireData(BValue.TYPEID));
		assertEquals(BValue.TYPEID, dataOnly.id(new BValue.Data()));
		assertNull(dataOnly.create(BValue.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> dataOnly.require(BValue.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> dataOnly.requireClassName(BValue.class.getName()));
		assertThrows(IllegalArgumentException.class, () -> dataOnly.id(new BValue()));
	}

	@Test
	public void extensionValidationChecksKindBeforeFactoryAndDeduplicatesBatch() {
		var beanOnly = Schema.dynamicBeanOnly("openBeanOnly").extensible().build();
		var dataFactoryCalls = new AtomicInteger();
		var badDataOnly = Schema.dataBean(BOnlyData.class, BOnlyData.TYPEID, () -> {
			dataFactoryCalls.incrementAndGet();
			return new BOnlyData();
		}).build();
		assertThrows(IllegalArgumentException.class, () -> Schema.builder().extend(beanOnly, badDataOnly).build());
		assertEquals(0, dataFactoryCalls.get());
		assertThrows(IllegalArgumentException.class, () ->
				Schema.builder().extend(beanOnly, Schema.key(BValue.class).build()).build());
		assertThrows(IllegalArgumentException.class, () ->
				Schema.builder().extend(beanOnly, Schema.bean(BValue.class, 0, BValue::new).build()).build());

		var beanFactoryCalls = new AtomicInteger();
		var candidate = Schema.bean(BSimple.class, BSimple.TYPEID, () -> {
			beanFactoryCalls.incrementAndGet();
			return new BSimple();
		}, BSimple.Data.class, () -> {
			dataFactoryCalls.incrementAndGet();
			return new BSimple.Data();
		}).build();
		Schema.builder().extend(beanOnly, candidate, candidate).build();
		assertEquals(1, beanFactoryCalls.get());
		assertEquals(0, dataFactoryCalls.get());
		assertNull(beanOnly.createData(BSimple.TYPEID));
		assertThrows(IllegalArgumentException.class, () -> beanOnly.id(new BSimple.Data()));
	}

	@Test
	public void requireClassNameResolvesStaticAndExtendedCandidates() {
		var registry = Schema.dynamicBeanOnly("byClassName").extensible()
				.candidate(BValue.TYPEID, BValue.class).build();
		assertInstanceOf(BValue.class, registry.requireClassName(BValue.class.getName()));
		assertInstanceOf(BValue.class, registry.requireClassName(BValue.class.getName()));
		assertThrows(IllegalArgumentException.class, () -> registry.requireClassName(BSimple.class.getName()));

		Schema.builder().extend(registry, BSimple.SCHEMA).build();
		assertInstanceOf(BSimple.class, registry.requireClassName(BSimple.class.getName()));
		assertInstanceOf(BValue.class, registry.requireClassName(BValue.class.getName()));
	}
}
