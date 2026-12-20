package com.forge.runtime;

import com.forge.common.config.ForgeProperties;
import com.forge.runtime.config.AskProperties;
import com.forge.runtime.config.AuditClientProperties;
import com.forge.runtime.config.ChannelGatewayProperties;
import com.forge.runtime.config.KnowledgeProperties;
import com.forge.runtime.config.MemberDirectoryProperties;
import com.forge.runtime.config.ReportProperties;
import com.forge.runtime.run.RunProperties;
import com.forge.runtime.workflow.WorkflowProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication
@EnableConfigurationProperties({ForgeProperties.class, KnowledgeProperties.class,
        AskProperties.class, AuditClientProperties.class, MemberDirectoryProperties.class,
        ChannelGatewayProperties.class, ReportProperties.class, RunProperties.class,
        WorkflowProperties.class})
public class ForgeRuntimeApplication {

    public static void main(String[] args) {
        ConfigurableApplicationContext context = SpringApplication.run(ForgeRuntimeApplication.class, args);
        if (context.getEnvironment().getProperty("forge.migrate-only", Boolean.class, false)) {
            System.exit(SpringApplication.exit(context, () -> 0));
        }
    }
}
