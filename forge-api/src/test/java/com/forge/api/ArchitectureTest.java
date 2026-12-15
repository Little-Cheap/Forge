package com.forge.api;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * 架构守护：服务之间只允许依赖 common/contracts/spi，禁止互相依赖实现模块。
 * 见 docs/architecture/09-tech-stack-repo.md 第 4.2 节。
 */
@AnalyzeClasses(packages = "com.forge", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule api_must_not_depend_on_other_services =
            noClasses().that().resideInAPackage("com.forge.api..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("com.forge.runtime..", "com.forge.modelgateway..", "com.forge.channel..");

    @ArchTest
    static final ArchRule common_must_not_depend_on_services =
            noClasses().that().resideInAPackage("com.forge.common..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("com.forge.api..", "com.forge.runtime..",
                            "com.forge.modelgateway..", "com.forge.channel..");

    @ArchTest
    static final ArchRule contracts_must_not_depend_on_services =
            noClasses().that().resideInAPackage("com.forge.contracts..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("com.forge.api..", "com.forge.runtime..",
                            "com.forge.modelgateway..", "com.forge.channel..");
}
