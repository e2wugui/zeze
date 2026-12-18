package Zeze.Dbh2;

import java.nio.file.Path;
import Zeze.Transaction.Procedure;
import harness.Extra;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * FND20 GA-C04回归：master侧建表的暂时性异常失败必须落在GA-D04重试白名单内。
 * createBucketRafts超时/建桶rpc失败等异常从ProcessCreateTableRequest逃逸，master侧
 * MasterService是noProcedure+None级，派发层把异常统一翻成Procedure.Exception(-1)回客户端
 * （Task.callFuncCore的通用翻译）。bug时白名单只认eTableNotFound/eTooFewManager，
 * rc==-1立即setException：扩容滚动窗口内应用启动直接终止。修复=白名单追加-1，
 * 重试并以GA-D04总预算兜底（码面无法区分暂时/永久）。
 * 形态：纯桩直构（对齐TestFnd19GAD04）：脚本化MasterAgent按序回码。
 */
@Fast
@Extra
public class TestCreateTableRetryExceptionCode {

	@Timeout(60)
	@Test
	public void testProcedureExceptionRetriedUntilSuccess(@TempDir Path tempDir) throws Exception {
		TestCreateTableRetryWhitelist.assertRetried(tempDir, 831, (int)Procedure.Exception, 0);
	}
}
