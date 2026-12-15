package com.forge.api.internal;

import com.forge.common.config.ForgeProperties;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.contracts.audit.AuditEventCommand;
import com.forge.spi.audit.AuditSink;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 内部批量审计写入：其他服务不自建 audit schema，统一走这里。 */
@RestController
@RequestMapping("/internal/v1/audit")
public class InternalAuditController {

    private final AuditSink auditSink;
    private final ForgeProperties properties;

    public InternalAuditController(AuditSink auditSink, ForgeProperties properties) {
        this.auditSink = auditSink;
        this.properties = properties;
    }

    @PostMapping("/events")
    public ResponseEntity<Map<String, Object>> ingest(
            @Valid @RequestBody List<@Valid AuditEventCommand> events) {
        if (events.size() > properties.audit().batchSize()) {
            throw ForgeException.badRequest(ErrorCodes.INVALID_ARGUMENT,
                    "单批审计事件不能超过 " + properties.audit().batchSize() + " 条");
        }
        TenantContextHolder.require();
        auditSink.write(events);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("accepted", events.size()));
    }
}
