package Temp;

import Zeze.Services.Daemon;
import demo.App;

public class TestSchemas {
	public static void main(String [] args) throws Exception {
		Zeze.DynamicFixtures.demoSchemas().build();
		System.setProperty(Daemon.propertyNameClearInUse, "true");
		App.startInstance();
		App.stopInstance();
	}
}
