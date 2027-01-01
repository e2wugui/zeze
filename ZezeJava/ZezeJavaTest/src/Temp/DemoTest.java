package Temp;

import demo.App;

public class DemoTest {
	public synchronized static void main(String args[]) throws Exception {
		Zeze.DynamicFixtures.demoSchemas().build();
		App.startInstance();
		try {
			DemoTest.class.wait();
		} finally {
			App.stopInstance();
		}
	}
}
