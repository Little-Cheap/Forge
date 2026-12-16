package com.forge.api.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.forge.contracts.app.AppTemplateView;
import com.forge.contracts.app.AppValidationView;
import com.forge.contracts.app.CreateAppRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AppSpecValidatorTest {

    private final AppStore store = mock(AppStore.class);
    private final AppSpecValidator validator = new AppSpecValidator(store);

    @Test
    void acceptsTemplateDocumentWithoutAgentOrKnowledgeBaseAsWarning() {
        AppValidationView result = validator.validate(templateDocument("tenant", List.of()));

        assertThat(result.valid()).isTrue();
        assertThat(result.issues()).anyMatch(issue -> "APP_CAPABILITY_EMPTY".equals(issue.code()));
    }

    @Test
    void rejectsUnknownAgentAndUnpublishedAgent() {
        when(store.findAgentByKey(anyString())).thenReturn(null);
        Map<String, Object> document = templateDocument("tenant", List.of());
        spec(document).put("agentRef", "missing-agent");
        AppValidationView missing = validator.validate(document);
        assertThat(missing.valid()).isFalse();
        assertThat(missing.issues()).anyMatch(issue -> "APP_AGENT_NOT_FOUND".equals(issue.code()));

        when(store.findAgentByKey("draft-agent"))
                .thenReturn(new AppRows.AgentRefRow(null, "active", null));
        spec(document).put("agentRef", "draft-agent");
        AppValidationView unpublished = validator.validate(document);
        assertThat(unpublished.issues())
                .anyMatch(issue -> "APP_AGENT_NOT_PUBLISHED".equals(issue.code()));
    }

    @Test
    void rejectsRolesVisibilityWithoutRoles() {
        AppValidationView result = validator.validate(templateDocument("roles", List.of()));
        assertThat(result.valid()).isFalse();
        assertThat(result.issues()).anyMatch(issue -> "APP_ROLES_REQUIRED".equals(issue.code()));
    }

    @Test
    void rejectsInvalidScheduleCronAndUnknownPageType() {
        Map<String, Object> document = templateDocument("tenant", List.of());
        Map<String, Object> trigger = new LinkedHashMap<>();
        trigger.put("type", "schedule");
        trigger.put("key", "weekly");
        trigger.put("config", Map.of("cron", "not-a-cron"));
        spec(document).put("triggers", List.of(trigger));
        page(document).put("type", "dashboard");

        AppValidationView result = validator.validate(document);
        assertThat(result.valid()).isFalse();
        assertThat(result.issues()).anyMatch(issue -> "APP_SCHEDULE_CRON_INVALID".equals(issue.code()));
        assertThat(result.issues()).anyMatch(issue -> "APP_PAGE_TYPE_INVALID".equals(issue.code()));
    }

    @Test
    void rejectsPrivateAnonymousConflictAndBadResources() {
        Map<String, Object> document = templateDocument("private", List.of());
        permissions(document).put("allowAnonymous", true);
        resources(document).put("memory", "1024 megabytes");

        AppValidationView result = validator.validate(document);
        assertThat(result.valid()).isFalse();
        assertThat(result.issues()).anyMatch(issue -> "APP_ANONYMOUS_CONFLICT".equals(issue.code()));
        assertThat(result.issues()).anyMatch(issue -> "APP_MEMORY_INVALID".equals(issue.code()));
    }

    private Map<String, Object> templateDocument(String visibility, List<String> roles) {
        AppTemplates templates = new AppTemplates();
        AppTemplateView template = templates.require(AppTemplates.FORM);
        CreateAppRequest request = new CreateAppRequest("sales-form", "销售表单", "测试应用",
                template.key(), null, null, "form", visibility, new ArrayList<>(roles), false,
                null, "test");
        return templates.build(template, request);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> spec(Map<String, Object> document) {
        return (Map<String, Object>) document.get("spec");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> permissions(Map<String, Object> document) {
        return (Map<String, Object>) spec(document).get("permissions");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> resources(Map<String, Object> document) {
        return (Map<String, Object>) spec(document).get("resources");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> page(Map<String, Object> document) {
        return ((List<Map<String, Object>>) spec(document).get("pages")).get(0);
    }
}
