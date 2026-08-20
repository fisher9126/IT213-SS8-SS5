package com.rikkei.multitenant.dto;

import java.util.List;

/** DTO cho RAG đa tenant. */
public final class RagDtos {

    private RagDtos() {}

    public record ChatRequest(String question) {}

    public record DocRef(String content, String tenantId) {}

    public record ChatResponse(String answer, List<DocRef> references) {}
}
