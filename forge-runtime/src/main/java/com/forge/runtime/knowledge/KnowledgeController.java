package com.forge.runtime.knowledge;

import com.forge.contracts.common.PageResponse;
import com.forge.runtime.audit.AuditActor;
import jakarta.validation.Valid;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 知识库与文档接口（P1）。
 *
 * <p>所有租户数据访问经 TenantJdbc 在事务内设置 RLS 变量；检索在 SQL 阶段按租户与可见范围过滤。
 * 写操作（建库、上传、重建索引、删除）均写审计。
 */
@RestController
@RequestMapping("/api/v1")
public class KnowledgeController {

    private final KnowledgeBaseService knowledgeBaseService;
    private final DocumentService documentService;

    public KnowledgeController(KnowledgeBaseService knowledgeBaseService, DocumentService documentService) {
        this.knowledgeBaseService = knowledgeBaseService;
        this.documentService = documentService;
    }

    @GetMapping("/knowledge-bases")
    public Mono<List<KnowledgeBaseView>> listKnowledgeBases(ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> knowledgeBaseService.list(actor.tenant()));
    }

    @PostMapping("/knowledge-bases")
    public Mono<ResponseEntity<KnowledgeBaseView>> createKnowledgeBase(
            @Valid @RequestBody CreateKnowledgeBaseRequest request, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> knowledgeBaseService.create(actor, request))
                .map(view -> ResponseEntity.status(HttpStatus.CREATED).body(view));
    }

    @GetMapping("/knowledge-bases/{id}")
    public Mono<KnowledgeBaseView> getKnowledgeBase(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> knowledgeBaseService.get(actor.tenant(), id));
    }

    @DeleteMapping("/knowledge-bases/{id}")
    public Mono<ResponseEntity<Void>> deleteKnowledgeBase(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> {
            knowledgeBaseService.delete(actor, id);
            return ResponseEntity.noContent().build();
        });
    }

    @PostMapping("/knowledge-bases/{id}:query")
    public Mono<RetrievalResponse> query(@PathVariable String id,
                                         @Valid @RequestBody RetrieveRequest request,
                                         ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        RetrieveRequest scoped = new RetrieveRequest(request.query(), request.topK(), id);
        return blocking(() -> documentService.retrieve(actor.tenant(), scoped));
    }

    @GetMapping("/knowledge-bases/{id}/documents")
    public Mono<PageResponse<DocumentView>> listDocuments(
            @PathVariable String id,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String pageToken,
            ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> documentService.list(actor.tenant(), id, pageSize, pageToken));
    }

    @PostMapping(value = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<ResponseEntity<DocumentView>> uploadDocument(
            @RequestPart("kbId") String kbId,
            @RequestPart("file") FilePart file,
            ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        String filename = file.filename();
        return DataBufferUtils.join(file.content())
                .map(buffer -> toBytes(buffer))
                .defaultIfEmpty(new byte[0])
                .flatMap(bytes -> blocking(() -> documentService.upload(actor, kbId, filename, bytes)))
                .map(view -> ResponseEntity.status(HttpStatus.CREATED).body(view));
    }

    @GetMapping("/documents/{id}")
    public Mono<DocumentDetailView> documentDetail(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> documentService.detail(actor.tenant(), id));
    }

    @DeleteMapping("/documents/{id}")
    public Mono<ResponseEntity<Void>> deleteDocument(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> {
            documentService.delete(actor, id);
            return ResponseEntity.noContent().build();
        });
    }

    @PostMapping("/documents/{id}:reindex")
    public Mono<DocumentView> reindex(@PathVariable String id, ServerWebExchange exchange) {
        AuditActor actor = AuditActor.of(exchange);
        return blocking(() -> documentService.reindex(actor, id));
    }

    private static byte[] toBytes(DataBuffer buffer) {
        try {
            byte[] bytes = new byte[buffer.readableByteCount()];
            buffer.read(bytes);
            return bytes;
        } finally {
            DataBufferUtils.release(buffer);
        }
    }

    private static <T> Mono<T> blocking(Supplier<T> supplier) {
        return Mono.fromSupplier(supplier).subscribeOn(Schedulers.boundedElastic());
    }
}
