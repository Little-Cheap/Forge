package com.forge.common.tenant;

/** 租户隔离等级，见 docs/architecture/02-tenancy-iam-audit.md 第 1.1 节。 */
public enum IsolationLevel {
    L0,
    L1,
    L2
}
