package harness;

import org.junit.jupiter.api.Tag;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 集成功能测试标记（如 Dbh2、RocketMQ 和部分 Raft 场景）。
 * 即使同时标记 @Fast，也由 Gradle integrationTest 串行执行。
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Tag("extra")
public @interface Extra {
}
