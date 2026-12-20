package harness;

import org.junit.jupiter.api.Tag;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 自包含测试：不依赖外部 ServiceManager/GlobalCacheManager 进程和外部数据库，
 * 通常由 Gradle test 执行，标记 @Regression 的用例由 regressionTest 执行。
 * allFastTest 在同一 JVM 中执行两个子集，标记 @Extra 的用例归入 integrationTest。
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Tag("fast")
public @interface Fast {
}
