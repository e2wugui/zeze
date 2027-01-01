package Zezex;

import java.nio.file.Files;
import java.nio.file.Path;

import Zeze.Arch.Gen.GenModule;
import Game.App;
import Game.Rank.ModuleRank;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * 生成模式Start协议回归：Game.App在-GenFileSrcRoot下生成Redirect代码后【返回】，
 * 且无需构造空壳Game.App实例或调用stop。
 */
@Fast
@Isolated // 仍使用进程级 GenModule 和生成选项
public class TestGenModeStartReturnsAfterGenerate {
	@TempDir
	Path tempDir;

	@Test
	public void testStartGeneratesAndReturns() throws Exception {
		if (System.getProperty("GenFileSrcRoot") == null)
			Assertions.assertFalse(App.generateRedirectSourcesIfRequested(new String[0]));
		for (var name : new String[]{"initial", "restart"}) {
			var directory = Files.createDirectory(tempDir.resolve(name));
			Assertions.assertTrue(App.generateRedirectSourcesIfRequested(new String[]{"-GenFileSrcRoot", directory.toString()}));
			var file = directory.resolve(GenModule.REDIRECT_PREFIX
					+ ModuleRank.class.getName().replace('.', '_') + ".java");
			Assertions.assertTrue(Files.size(file) > 0, "生成文件不能为空: " + file);
		}
	}
}
