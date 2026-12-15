package com.forge.spi.credential;

/** 凭据租约 SPI：短期、一次性、绑定 Run 与工具，明文不落日志。 */
public interface CredentialStore {

    CredentialLease lease(LeaseRequest request);

    void revoke(String leaseId);

    record LeaseRequest(String tenantId, String credentialId, String purpose, String runId, String toolRef) {
    }

    record CredentialLease(String leaseId, String type, String material, String expiresAt) {
    }
}
