package Zeze.Services;

import java.nio.file.Path;
import Zeze.Config;

final class SmTestConfig {
	private SmTestConfig() {
	}

	// SM 将构造参数 autokeys 拼在 DbHome 后面，绝对路径应配置在 DbHome。
	static Config withDbHome(Path tempDir) throws Exception {
		var conf = new Config();
		var doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
		var el = doc.createElement("CustomizeConf");
		el.setAttribute("DbHome", tempDir.toString());
		conf.getCustomizes().put("Zeze.Services.ServiceManager", el);
		return conf;
	}
}
