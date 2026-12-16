package com.forge.modelgateway;

import com.forge.common.config.ForgeProperties;
import com.forge.modelgateway.config.MockModelProperties;
import com.forge.modelgateway.config.ModelGatewayProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication
@EnableConfigurationProperties({ForgeProperties.class, MockModelProperties.class, ModelGatewayProperties.class})
public class ForgeModelGatewayApplication {

    public static void main(String[] args) {
        ConfigurableApplicationContext context = SpringApplication.run(ForgeModelGatewayApplication.class, args);
        if (context.getEnvironment().getProperty("forge.migrate-only", Boolean.class, false)) {
            System.exit(SpringApplication.exit(context, () -> 0));
        }
    }
}
