package com.forge.channel;

import com.forge.channel.config.ChannelProperties;
import com.forge.channel.config.WeComProperties;
import com.forge.common.config.ForgeProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication
@EnableConfigurationProperties({ForgeProperties.class, ChannelProperties.class, WeComProperties.class})
public class ForgeChannelGatewayApplication {

    public static void main(String[] args) {
        ConfigurableApplicationContext context = SpringApplication.run(ForgeChannelGatewayApplication.class, args);
        if (context.getEnvironment().getProperty("forge.migrate-only", Boolean.class, false)) {
            System.exit(SpringApplication.exit(context, () -> 0));
        }
    }
}
