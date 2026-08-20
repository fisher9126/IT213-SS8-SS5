package com.rikkei.multitenant.controller;

import com.rikkei.multitenant.dto.RagDtos.ChatRequest;
import com.rikkei.multitenant.dto.RagDtos.ChatResponse;
import com.rikkei.multitenant.service.MultiTenantRAGService;
import org.springframework.web.bind.annotation.*;

/**
 * REST Controller cho RAG đa tenant.
 *
 * tenant_id LẤY TỪ HEADER (X-Tenant-Id), không cho client tự truyền trong body
 * để giảm rủi ro giả mạo (thực tế nên lấy từ JWT sau khi xác thực).
 *
 * curl -X POST localhost:8080/api/v1/rag/chat \
 *   -H "Content-Type: application/json" \
 *   -H "X-Tenant-Id: tenant-A" \
 *   -d '{"question":"Chính sách bảo hành của chúng tôi?"}'
 */
@RestController
@RequestMapping("/api/v1/rag")
public class MultiTenantRAGController {

    private final MultiTenantRAGService service;

    public MultiTenantRAGController(MultiTenantRAGService service) {
        this.service = service;
    }

    @PostMapping("/chat")
    public ChatResponse chat(@RequestHeader("X-Tenant-Id") String tenantId,
                             @RequestBody ChatRequest request) {
        return service.answer(tenantId, request.question());
    }
}
