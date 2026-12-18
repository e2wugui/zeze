package Zeze.Collections;

import java.util.Set;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.TypedSerializable;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestBeanFactory {
	@Test
	public void testFindClass() {
		Assertions.assertEquals(BValue.class, BeanFactory.findClass(BValue.TYPEID));
		Assertions.assertEquals(BValue.Data.class, BeanFactory.findDataClass(BValue.Data.TYPEID));
	}

	@Test
	public void testTypedSerializableRegisterAndRoundTrip() {
		Assertions.assertTrue(TypedSerializable.class.isSealed());
		Assertions.assertEquals(Set.of(Bean.class, Data.class),
				Set.of(TypedSerializable.class.getPermittedSubclasses()));

		Assertions.assertEquals(BValue.TYPEID, BeanFactory.typeId(BValue.class));
		Assertions.assertEquals(BValue.Data.TYPEID, BeanFactory.typeId(BValue.Data.class));
		Assertions.assertEquals(EmptyBean.TYPEID, BeanFactory.typeId(EmptyBean.class));
		Assertions.assertEquals(EmptyBean.Data.TYPEID, BeanFactory.typeId(EmptyBean.Data.class));

		var bean = new BValue();
		bean.setInt_1(42);
		bean.setString3("hello");
		var data = bean.toData();

		TypedSerializable typedBean = bean;
		TypedSerializable typedData = data;
		Assertions.assertEquals(BValue.TYPEID, BeanFactory.getSpecialTypeIdFromBean(typedBean));
		Assertions.assertEquals(BValue.TYPEID, BeanFactory.getSpecialTypeIdFromBean(typedData));

		var classFactory = new BeanFactory();
		var beanCtor = classFactory.register(BValue.class);
		var dataCtor = classFactory.register(BValue.Data.class);
		Assertions.assertInstanceOf(BValue.class, BeanFactory.invoke(beanCtor));
		Assertions.assertInstanceOf(BValue.Data.class, BeanFactory.invoke(dataCtor));

		var instanceFactory = new BeanFactory();
		Assertions.assertInstanceOf(BValue.class, BeanFactory.invoke(instanceFactory.register(typedBean)));
		Assertions.assertInstanceOf(BValue.Data.class, BeanFactory.invoke(instanceFactory.register(typedData)));

		var beanBb = BeanFactory.toByteBuffer(typedBean, null);
		var decodedBean = (BValue)instanceFactory.toBean(beanBb);
		Assertions.assertEquals(42, decodedBean.getInt_1());
		Assertions.assertEquals("hello", decodedBean.getString3());

		var beanBin = BeanFactory.toBinary(typedBean);
		var decodedBeanFromBin = (BValue)classFactory.toBean(beanBin);
		Assertions.assertEquals(42, decodedBeanFromBin.getInt_1());
		Assertions.assertEquals("hello", decodedBeanFromBin.getString3());

		var dataBb = ByteBuffer.Allocate(32);
		BeanFactory.toByteBuffer(typedData, dataBb);
		var decodedData = (BValue.Data)instanceFactory.toData(dataBb);
		Assertions.assertEquals(42, decodedData.getInt_1());
		Assertions.assertEquals("hello", decodedData.getString3());

		var dataBin = BeanFactory.toBinary(typedData);
		var decodedDataFromBin = (BValue.Data)classFactory.toData(dataBin);
		Assertions.assertEquals(42, decodedDataFromBin.getInt_1());
		Assertions.assertEquals("hello", decodedDataFromBin.getString3());
	}

	@Test
	public void testEmptyBeanAndDataSentinelSemantics() {
		var factory = new BeanFactory();

		var emptyBean1 = factory.createBeanFromSpecialTypeId(EmptyBean.TYPEID);
		var emptyBean2 = factory.createBeanFromSpecialTypeId(EmptyBean.TYPEID);
		Assertions.assertEquals(EmptyBean.class, emptyBean1.getClass());
		Assertions.assertNotSame(emptyBean1, emptyBean2);

		Assertions.assertSame(EmptyBean.Data.instance,
				factory.createDataFromSpecialTypeId(EmptyBean.Data.TYPEID));
		Assertions.assertSame(EmptyBean.Data.instance,
				BeanFactory.invoke(factory.register(EmptyBean.Data.class)));
		Assertions.assertSame(EmptyBean.Data.instance,
				BeanFactory.invoke(factory.register(EmptyBean.Data.instance)));
		Assertions.assertSame(EmptyBean.Data.instance,
				factory.createDataFromSpecialTypeId(EmptyBean.Data.TYPEID));

		Assertions.assertSame(EmptyBean.Data.instance,
				factory.toData(BeanFactory.toBinary(EmptyBean.Data.instance)));
		Assertions.assertEquals(EmptyBean.class,
				factory.toBean(BeanFactory.toBinary(new EmptyBean())).getClass());
	}
}
