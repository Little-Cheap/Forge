package com.forge.common.audit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记需要写审计的写操作。aspect 在方法成功或失败后落库（forge-api 的 audit schema）。
 * 只记录摘要与元数据，禁止把令牌、密码、完整提示词写入审计。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Audited {

    /** 动作，如 tenant.update、feature.flag.update。 */
    String action();

    /** 资源类型，如 tenant、feature_flag。 */
    String resourceType();

    /**
     * 资源 ID 所在的方法参数下标，默认 -1 表示自动取第一个 UUID 参数。
     * 用于 key 类资源（如功能开关）也能记录到具体资源。
     */
    int resourceIdArg() default -1;
}
