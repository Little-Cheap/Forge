package com.forge.channel.identity;

import java.time.OffsetDateTime;

/** 渠道身份绑定视图；open_id 属于渠道侧标识，可按管理员需要展示，不包含邮箱/手机号。 */
public record ChannelIdentityView(
        String id,
        String openId,
        String unionId,
        String userId,
        String displayName,
        String bindStatus,
        String bindMethod,
        String lastAttempt,
        OffsetDateTime boundAt,
        OffsetDateTime lastActiveAt) {
}
