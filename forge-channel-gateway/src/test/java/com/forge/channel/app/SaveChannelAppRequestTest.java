package com.forge.channel.app;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.List;
import org.junit.jupiter.api.Test;

class SaveChannelAppRequestTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void rejectsInvalidAppIdAndPolicy() {
        SaveChannelAppRequest request = new SaveChannelAppRequest("应用", "bad-id", null, null, null,
                null, true, "everyone", false, List.of(), "default");
        assertThat(validator.validate(request)).extracting(violation -> violation.getPropertyPath().toString())
                .contains("appId", "unboundPolicy");
    }

    @Test
    void acceptsFeishuAppId() {
        SaveChannelAppRequest request = new SaveChannelAppRequest("应用", "cli_abc12345", null, null,
                null, null, true, "guide", false, List.of(), "default");
        assertThat(validator.validate(request)).isEmpty();
    }
}
