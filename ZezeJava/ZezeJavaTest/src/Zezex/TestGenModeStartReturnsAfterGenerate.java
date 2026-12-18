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
 * 生成模式Start协议回归：Game.App在-GenFileSrcRoot下生成Redirect代码后【返回】。
 * 原实现createRedirectModules内System.exit(0)——进程内不可测试（一调即杀JVM）、
 * 隐式控制流、跳过一切清理；重构后终止权归应用层（main见Start返回值不进入wait，
 * 进程自然退出）。Start能执行到断言即"不再exit"的核心证明。
 */
@Fast
@Isolated // 仍使用进程级 GenModule 和生成选项
public class TestGenModeStartReturnsAfterGenerate {
	@TempDir
	Path tempDir;

	@Test
	public void testStartGeneratesAndReturns() throws Exception {
		var app = new App();
		for (var name : new String[]{"initial", "restart"}) {
			var directory = Files.createDirectory(tempDir.resolve(name));
			try {
				Assertions.assertEquals(directory.toString(),
						app.Start(new String[]{"-GenFileSrcRoot", directory.toString()}));
				var file = directory.resolve(GenModule.REDIRECT_PREFIX
						+ ModuleRank.class.getName().replace('.', '_') + ".java");
				Assertions.assertTrue(Files.size(file) > 0, "生成文件不能为空: " + file);
			} finally {
				app.Stop();
			}
		}
	}
}
