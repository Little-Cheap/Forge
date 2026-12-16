package com.forge.channel.app;

import com.forge.common.tenant.TenantContext;
import java.util.Optional;
import java.util.UUID;

/**
 * 企业微信应用配置读取的最小接口。出站发送只依赖这个接口，
 * 便于用内存实现在本地 mock 企微服务上验证退避重试，不必启动数据库。
 */
public interface WeComAppLookup {

    Optional<WeComAppConfig> findById(TenantContext tenant, UUID appId);
}
