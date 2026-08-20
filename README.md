# SS8 — BÀI 5: RAG Đa Khách Hàng (Multi-tenant) & Tối ưu HNSW

**Công nghệ:** Java 17 · Spring Boot 3.3 · Spring AI 1.0 · Supabase PostgreSQL + pgvector

CRM SaaS phục vụ nhiều tenant trên cùng một DB. Tài liệu của tenant nào chỉ trả lời cho tenant đó (không rò rỉ chéo), và tìm kiếm được tăng tốc bằng chỉ mục HNSW.

---

## 1. Sơ đồ luồng dữ liệu (ASCII)

```
  Nhân viên Tenant A
       │  POST /api/v1/rag/chat
       │  Header: X-Tenant-Id: tenant-A
       │  Body: { question }
       ▼
┌────────────────────────────┐
│  MultiTenantRAGController    │  lấy tenantId TỪ HEADER
└──────────────┬─────────────┘
               ▼
┌────────────────────────────────────┐
│  MultiTenantRAGService.answer(       │
│     tenantId, question)              │
│  → tạo Filter: tenant_id == tenant-A │
└──────────────┬──────────────────────┘
               ▼
┌────────────────────────────────────┐
│  Embedding + similaritySearch         │
│  SearchRequest{ topK, threshold,      │
│                 filterExpression }    │
└──────────────┬──────────────────────┘
               ▼
┌────────────────────────────────────┐
│  Supabase pgvector (vector_store)     │
│  HNSW index + filter metadata         │
│  metadata->>'tenant_id' = 'tenant-A'  │  ◄── CHỈ quét chunk của Tenant A
└──────────────┬──────────────────────┘
               ▼  (tài liệu Tenant B bị loại hoàn toàn)
┌────────────────────────────────────┐
│  Ghép context + gọi ChatModel (LLM)   │
└──────────────┬──────────────────────┘
               ▼
   ChatResponse { answer, references[] }  ──► trả về nhân viên Tenant A
```

## 2. SQL khởi tạo bảng + HNSW index

Xem `src/main/resources/db/schema.sql`. Điểm chính:

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS vector_store (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    content TEXT,
    metadata JSONB,          -- chứa tenant_id
    embedding VECTOR(1536)
);

-- HNSW index dùng toán tử cosine
CREATE INDEX idx_vector_store_hnsw
    ON vector_store USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64);

-- index phụ để lọc tenant nhanh
CREATE INDEX idx_vector_store_tenant
    ON vector_store ((metadata ->> 'tenant_id'));
```

## 3. Mã nguồn — cấu trúc

```
ss8/bt5/
├── pom.xml
└── src/main/
    ├── java/com/rikkei/multitenant/
    │   ├── MultiTenantRagApplication.java
    │   ├── dto/RagDtos.java                       # ChatRequest / ChatResponse / DocRef
    │   ├── service/MultiTenantRAGService.java     # metadata filter theo tenant_id
    │   └── controller/MultiTenantRAGController.java  # tenant_id từ header X-Tenant-Id
    └── resources/
        ├── application.yml                         # initialize-schema=false (dùng schema.sql thủ công)
        └── db/schema.sql                           # bảng + HNSW index
```

Trọng tâm `MultiTenantRAGService`: dựng `Filter.Expression` `tenant_id == <tenantId>` bằng `FilterExpressionBuilder`, gắn vào `SearchRequest.filterExpression(...)` trước khi `similaritySearch`. pgvector chỉ khớp chunk của đúng tenant.

## 4. Giải thích giải pháp phân tách tenant

- **Nguồn tenant_id đáng tin:** lấy từ **header `X-Tenant-Id`** (thực tế nên rút từ JWT sau xác thực), KHÔNG để client tự nhét vào body — giảm giả mạo.
- **Ép filter ở tầng truy vấn:** điều kiện `metadata.tenant_id = ?` được thêm tự động trong Service; nếu thiếu tenant_id, Service ném lỗi và từ chối truy vấn → không bao giờ có truy vấn "không lọc" chạm toàn bộ bảng.
- **Chống rò rỉ chéo:** vì filter nằm ngay trong câu truy vấn xuống DB, tài liệu tenant khác bị loại từ gốc, không lọt vào context gửi cho LLM.
- **Hiệu năng:** HNSW index (`vector_cosine_ops`) thay sequential scan → tìm tương đồng nhanh trên hàng triệu chunk; thêm index trên `metadata->>'tenant_id'` giúp bước lọc tenant nhẹ. Có thể `SET hnsw.ef_search = 100;` để tăng recall khi cần.

## 5. Cách chạy & minh chứng

```bash
# 1. Chạy schema.sql trên Supabase/Postgres để tạo bảng + HNSW index, rồi nạp dữ liệu 2 tenant.
# 2. Chạy app:
export OPENAI_API_KEY=sk-...
export DB_HOST=... DB_NAME=... DB_USER=... DB_PASSWORD=...
cd ss8/bt5 && mvn spring-boot:run
```

```bash
# Nhân viên Tenant A hỏi -> chỉ nhận tài liệu Tenant A
curl -X POST localhost:8080/api/v1/rag/chat \
  -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-A" \
  -d '{"question":"Chính sách bảo hành của chúng tôi?"}'
```

### Log kỳ vọng (chứng minh cô lập tenant)

```
[TENANT=tenant-A] Query='Chính sách bảo hành của chúng tôi?' -> tim thay 3 chunk (da loc theo tenant)
   -> references đều có tenant_id = tenant-A

[TENANT=tenant-B] Query='...' -> tim thay 2 chunk (da loc theo tenant)
   -> references đều có tenant_id = tenant-B
```

Điểm cần chỉ ra khi nộp: với cùng câu hỏi, đổi header `X-Tenant-Id` từ A sang B sẽ ra tập tài liệu khác nhau; references của A không bao giờ chứa dữ liệu B.

## Ghi chú
- Đặt tại `ss8/bt5`.
- `initialize-schema=false` vì bảng + HNSW index tạo thủ công bằng `schema.sql` (tránh Spring tạo lại làm mất index tùy chỉnh).
- Đề yêu cầu **push GitHub + nộp link repo riêng** — bạn tạo repo, push `ss8/bt5`, dán log chạy thật vào bài.
- API `FilterExpressionBuilder` / `SearchRequest.filterExpression` có thể khác nhẹ giữa các bản Spring AI — đối chiếu phiên bản lớp bạn dùng. Tôi chưa build/chạy trong môi trường này.
