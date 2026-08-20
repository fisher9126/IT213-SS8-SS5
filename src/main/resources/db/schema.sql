-- ============================================================
-- Bài 5 (SS8): Khởi tạo bảng vector_store + chỉ mục HNSW cho RAG đa tenant
-- Chạy trên Supabase PostgreSQL.
-- ============================================================

-- 1. Bật extension pgvector
CREATE EXTENSION IF NOT EXISTS vector;

-- (Tùy chọn) extension sinh UUID
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- 2. Bảng vector_store theo chuẩn Spring AI PgVectorStore
--    - content : nội dung chunk tài liệu
--    - metadata: JSONB, chứa tenant_id để phân tách đa khách hàng
--    - embedding: vector 1536 chiều (khớp text-embedding-3-small)
CREATE TABLE IF NOT EXISTS vector_store (
    id          UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    content     TEXT,
    metadata    JSONB,
    embedding   VECTOR(1536)
);

-- 3. CHỈ MỤC HNSW cho tìm kiếm tương đồng cosine (tăng tốc so với sequential scan)
--    vector_cosine_ops = toán tử khoảng cách cosine.
--    m, ef_construction: tham số đánh đổi giữa chất lượng recall và tốc độ build.
CREATE INDEX IF NOT EXISTS idx_vector_store_hnsw
    ON vector_store
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64);

-- 4. Chỉ mục phụ trên tenant_id trong metadata (JSONB) để lọc tenant nhanh.
--    Giúp điều kiện lọc metadata theo tenant_id được index hỗ trợ.
CREATE INDEX IF NOT EXISTS idx_vector_store_tenant
    ON vector_store ((metadata ->> 'tenant_id'));

-- Gợi ý khi truy vấn: có thể tăng ef_search để cải thiện recall:
--   SET hnsw.ef_search = 100;
