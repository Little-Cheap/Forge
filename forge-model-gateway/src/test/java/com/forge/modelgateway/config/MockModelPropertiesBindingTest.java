package com.forge.modelgateway.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** 校验 Mock 工具计划的配置绑定，避免本地联调时因配置解析失败而启动不了网关。 */
class MockModelPropertiesBindingTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class);

    @Test
    void bindsEmptyToolPlanByDefault() {
        runner.run(context -> assertTrue(context.getBean(MockModelProperties.class)
                .getToolPlan().isEmpty()));
    }

    @Test
    void bindsToolPlanWithArguments() {
        runner.withPropertyValues(
                        "forge.mock.tool-plan[0].tool=echo",
                        "forge.mock.tool-plan[0].arguments.message=你好",
                        "forge.mock.tool-plan[1].tool=create_ticket",
                        "forge.mock.tool-plan[1].arguments.subject=售后跟进")
                .run(context -> {
                    MockModelProperties properties = context.getBean(MockModelProperties.class);
                    assertEquals(2, properties.getToolPlan().size());
                    assertEquals("echo", properties.getToolPlan().get(0).tool());
                    assertEquals("你好", properties.getToolPlan().get(0).arguments().get("message"));
                });
    }

    @Configuration
    @EnableConfigurationProperties(MockModelProperties.class)
    static class Config {
    }
}
