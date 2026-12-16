package com.forge.api;

import com.forge.api.app.AppPlatformProperties;
import com.forge.common.config.ForgeProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication
@EnableConfigurationProperties({ForgeProperties.class, AppPlatformProperties.class})
public class ForgeApiApplication {

    public static void main(String[] args) {
        ConfigurableApplicationContext context = SpringApplication.run(ForgeApiApplication.class, args);
        // 迁移专用模式：Flyway 在上下文刷新阶段执行完毕，随后退出，供 make migrate 使用。
        if (context.getEnvironment().getProperty("forge.migrate-only", Boolean.class, false)) {
            System.exit(SpringApplication.exit(context, () -> 0));
        }
    }
}
