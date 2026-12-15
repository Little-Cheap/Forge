package com.forge.spi.audit;

import com.forge.contracts.audit.AuditEventCommand;
import java.util.List;

/**
 * 审计投递 SPI。forge-api 实现为 JDBC（哈希链）；后续可替换为 Outbox + 批量内部接口。
 */
public interface AuditSink {

    void write(List<AuditEventCommand> events);
}
