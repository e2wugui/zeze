package Zeze.Transaction;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;

import Zeze.Transaction.Collections.List1Meta;
import Zeze.Transaction.Collections.List2Meta;
import Zeze.Transaction.Collections.List1Change;
import Zeze.Transaction.Collections.List2Change;
import Zeze.Transaction.Collections.Map1Change;
import Zeze.Transaction.Collections.Map2Change;
import Zeze.Transaction.Collections.Set1Change;
import Zeze.Transaction.Collections.SortedMap1Change;
import Zeze.Transaction.Collections.SortedMap2Change;
import Zeze.Transaction.Collections.Map1Meta;
import Zeze.Transaction.Collections.Map2Meta;
import Zeze.Transaction.Collections.Meta1;
import Zeze.Transaction.Collections.Meta2;
import Zeze.Transaction.Collections.PList1;
import Zeze.Transaction.Collections.PList2;
import Zeze.Transaction.Collections.PMap1;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Transaction.Collections.PSet1;
import Zeze.Transaction.Collections.PSortedMap1;
import Zeze.Transaction.Collections.PSortedMap2;
import Zeze.Transaction.Collections.Set1Meta;
import Zeze.Transaction.Collections.SortedMap1Meta;
import Zeze.Transaction.Collections.SortedMap2Meta;
import Zeze.Transaction.GTable.GTable1;
import Zeze.Transaction.GTable.GTable2;
import demo.Module1.BValue;
import dynamicred.Demo.AmountValue;
import dynamicred.Demo.Order;
import dynamicred.Demo.QuantityValue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** 校验容器和日志的元数据参数，以及元数据基类的封闭层级和构造器可见性。 */
@Fast
public class TestMetaFamilyStructure {

	private static void assertNoBaseMetaParam(Class<?> container) {
		var constructors = container.getConstructors();
		Assertions.assertTrue(constructors.length > 0, container::getName);
		for (Constructor<?> ctor : constructors) {
			for (Class<?> param : ctor.getParameterTypes()) {
				Assertions.assertNotEquals(Meta1.class, param,
						container.getSimpleName() + " 公共构造器不得收基类 Meta1: " + ctor);
				Assertions.assertNotEquals(Meta2.class, param,
						container.getSimpleName() + " 公共构造器不得收基类 Meta2: " + ctor);
			}
		}
	}

	private static void assertChangeMeta(Class<?> changeType, Class<?> metaType) {
		Assertions.assertEquals(0, changeType.getConstructors().length, changeType::getName);
		var constructors = changeType.getDeclaredConstructors();
		Assertions.assertTrue(constructors.length > 0, changeType::getName);
		for (var ctor : constructors)
			Assertions.assertTrue(Arrays.asList(ctor.getParameterTypes()).contains(metaType), ctor::toString);
	}

	private static void assertPermits(Class<?> base, Class<?>... subclasses) {
		Assertions.assertTrue(base.isSealed(), base::getName);
		Assertions.assertEquals(Set.of(subclasses), Set.of(base.getPermittedSubclasses()), base::getName);
	}

	@Test
	public void testMetaFamiliesAreSealed() {
		var beanValueMapMeta = Map2Meta.class.getSuperclass();
		assertPermits(Meta1.class, List1Meta.class, List2Meta.class, Set1Meta.class);
		assertPermits(Meta2.class, Map1Meta.class, SortedMap1Meta.class, beanValueMapMeta);
		assertPermits(beanValueMapMeta, Map2Meta.class, SortedMap2Meta.class);
	}

	@Test
	public void testChangeConstructorsAreInternalAndTakeTheirOwnMeta() {
		assertChangeMeta(List1Change.class, List1Meta.class);
		assertChangeMeta(List2Change.class, List2Meta.class);
		assertChangeMeta(Set1Change.class, Set1Meta.class);
		assertChangeMeta(Map1Change.class, Map1Meta.class);
		assertChangeMeta(Map2Change.class, Map2Meta.class);
		assertChangeMeta(SortedMap1Change.class, SortedMap1Meta.class);
		assertChangeMeta(SortedMap2Change.class, SortedMap2Meta.class);
	}

	@Test
	public void testContainerCtorsTakeNoBaseMeta() {
		for (var container : new Class<?>[] {
				PMap1.class, PMap2.class, PSortedMap1.class, PSortedMap2.class,
				PList1.class, PList2.class, PSet1.class,
				Zeze.Transaction.GTable.BeanMap1.class, Zeze.Transaction.GTable.BeanMap2.class})
			assertNoBaseMetaParam(container);
	}

	@Test
	public void testMetaAndGTableFactoryConstructorVisibility() {
		int accessMask = Modifier.PUBLIC | Modifier.PROTECTED | Modifier.PRIVATE;
		for (var base : new Class<?>[] {Meta1.class, Meta2.class, Map2Meta.class.getSuperclass()})
			for (Constructor<?> ctor : base.getDeclaredConstructors())
				Assertions.assertEquals(0, ctor.getModifiers() & accessMask, ctor::toString);

		for (var concrete : new Class<?>[] {
				List1Meta.class, List2Meta.class, Set1Meta.class,
				Map1Meta.class, Map2Meta.class, SortedMap1Meta.class, SortedMap2Meta.class,
				GTable1.Factory.class, GTable2.Factory.class})
			for (var ctor : concrete.getDeclaredConstructors())
				Assertions.assertTrue(Modifier.isPrivate(ctor.getModifiers()), ctor::toString);
	}

	@Test
	public void testSameFamilyStillWork() {
		var order = new Order();
		var source = new BValue();
		source.setInt_1(17);
		for (var map : java.util.List.of(new PMap2<>(Map2Meta.get(Long.class, BValue.class)),
				new PMap2<>(Map2Meta.create(Long.class, BValue.class, BValue::new)))) {
			map.put(1L, source);
			var copy = map.copy();
			Assertions.assertEquals(source, copy.get(1L));
			copy.put(2L, new BValue());
			Assertions.assertEquals(2, copy.size());
			Assertions.assertEquals(1, map.size());
		}
		for (var map : java.util.List.of(new PSortedMap2<>(SortedMap2Meta.get(Long.class, BValue.class)),
				new PSortedMap2<>(SortedMap2Meta.create(Long.class, BValue.class, BValue::new)))) {
			map.put(1L, source);
			var copy = map.copy();
			Assertions.assertEquals(source, copy.get(1L));
			copy.put(2L, new BValue());
			Assertions.assertEquals(2, copy.size());
			Assertions.assertEquals(1, map.size());
		}
		order.getQuantityMap().put(1, new QuantityValue());
		order.getAmountSorted().put(1, new AmountValue());
		Assertions.assertNotNull(order.getQuantityMap().copy().get(1));
		Assertions.assertNotNull(order.getAmountSorted().copy().get(1));
		var map = new PMap1<>(Map1Meta.get(Long.class, String.class));
		var sorted = new PSortedMap1<>(SortedMap1Meta.get(Long.class, String.class));
		map.put(1L, "value");
		sorted.put(1L, "value");
		Assertions.assertEquals("value", map.copy().get(1L));
		Assertions.assertEquals("value", sorted.copy().get(1L));
		var scalars = new PList1<>(List1Meta.get(Long.class));
		var beans = new PList2<>(List2Meta.get(BValue.class));
		var set = new PSet1<>(Set1Meta.get(Long.class));
		scalars.add(1L);
		beans.add(source);
		set.add(1L);
		Assertions.assertEquals(1L, scalars.copy().get(0).longValue());
		Assertions.assertEquals(source, beans.copy().get(0));
		Assertions.assertTrue(set.copy().contains(1L));
	}
}
