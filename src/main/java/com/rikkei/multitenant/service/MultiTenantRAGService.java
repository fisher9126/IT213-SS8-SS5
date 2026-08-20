package com.rikkei.multitenant.service;

import com.rikkei.multitenant.dto.RagDtos.ChatResponse;
import com.rikkei.multitenant.dto.RagDtos.DocRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * RAG Service đa tenant.
 *
 * PHÂN TÁCH TENANT (chống rò rỉ chéo):
 *   Mỗi truy vấn BẮT BUỘC kèm tenant_id. Service tự thêm điều kiện lọc metadata
 *   metadata.tenant_id == <tenantId> vào SearchRequest TRƯỚC khi gửi xuống pgvector.
 *   Nhờ vậy pgvector chỉ quét/khớp các chunk thuộc đúng tenant đó.
 *
 * HIỆU NĂNG:
 *   Bảng vector_store đã có HNSW index (xem db/schema.sql), nên tìm kiếm tương đồng
 *   không còn sequential scan; kèm chỉ mục trên metadata->>'tenant_id' để lọc nhanh.
 */
@Service
public class MultiTenantRAGService {

    private static final Logger log = LoggerFactory.getLogger(MultiTenantRAGService.class);

    private static final int TOP_K = 4;
    private static final double THRESHOLD = 0.5;

    private final VectorStore vectorStore;
    private final ChatModel chatModel;

    public MultiTenantRAGService(VectorStore vectorStore, ChatModel chatModel) {
        this.vectorStore = vectorStore;
        this.chatModel = chatModel;
    }

    public ChatResponse answer(String tenantId, String question) {
        if (!StringUtils.hasText(tenantId)) {
            throw new IllegalArgumentException("Thiếu tenant_id — từ chối truy vấn để tránh rò rỉ dữ liệu.");
        }

        // --- Bắt buộc: filter metadata theo tenant_id ---
        Filter.Expression tenantFilter = new FilterExpressionBuilder()
                .eq("tenant_id", tenantId)
                .build();

        SearchRequest request = SearchRequest.builder()
                .query(question)
                .topK(TOP_K)
                .similarityThreshold(THRESHOLD)
                .filterExpression(tenantFilter)   // <-- điểm mấu chốt phân tách tenant
                .build();

        List<Document> docs = vectorStore.similaritySearch(request);
        int found = (docs == null) ? 0 : docs.size();
        log.info("[TENANT={}] Query='{}' -> tim thay {} chunk (da loc theo tenant)", tenantId, question, found);

        if (docs == null || docs.isEmpty()) {
            return new ChatResponse(
                    "Xin lỗi, không tìm thấy tài liệu phù hợp cho câu hỏi của bạn trong dữ liệu của đơn vị.",
                    List.of());
        }

        // Ghép context + gọi LLM
        String context = docs.stream()
                .map(Document::getText)
                .reduce("", (a, b) -> a + "\n- " + b);

        String prompt = """
                Bạn là trợ lý CRM. Chỉ trả lời dựa trên CONTEXT dưới đây, không bịa thông tin.

                CONTEXT:
                %s

                CÂU HỎI: %s
                """.formatted(context, question);

        String answer = chatModel.call(prompt);

        List<DocRef> refs = docs.stream()
                .map(d -> new DocRef(d.getText(),
                        String.valueOf(d.getMetadata().get("tenant_id"))))
                .toList();

        return new ChatResponse(answer, refs);
    }
}
