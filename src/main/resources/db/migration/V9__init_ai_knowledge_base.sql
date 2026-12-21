-- Flyway V9: Spring AI pgvector store + Enterprise PDF Knowledge Base metadata

CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS hstore;
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- Standard Spring AI PgVectorStore table (768 dimensions for Google Gemini text-embedding-004)
CREATE TABLE IF NOT EXISTS vector_store (
    id        UUID DEFAULT uuid_generate_v4() PRIMARY KEY,
    content   TEXT,
    metadata  JSONB,
    embedding vector(768)
);

CREATE INDEX IF NOT EXISTS idx_vector_store_embedding_hnsw
    ON vector_store USING HNSW (embedding vector_cosine_ops);

CREATE INDEX IF NOT EXISTS idx_vector_store_metadata_gin
    ON vector_store USING GIN (metadata);

-- Uploaded enterprise PDF documents (MAFF crop manuals, disease guides, weather SOPs)
CREATE TABLE IF NOT EXISTS knowledge_documents (
    id              BIGSERIAL PRIMARY KEY,
    title           VARCHAR(255) NOT NULL,
    file_name       VARCHAR(255) NOT NULL,
    category        VARCHAR(64) NOT NULL DEFAULT 'AGRICULTURE',
    crop_code       VARCHAR(32),
    storage_bucket  VARCHAR(128),
    storage_key     VARCHAR(512),
    file_size_bytes BIGINT NOT NULL DEFAULT 0,
    page_count      INT NOT NULL DEFAULT 0,
    chunk_count     INT NOT NULL DEFAULT 0,
    status          VARCHAR(32) NOT NULL DEFAULT 'INDEXED',
    uploaded_by     BIGINT,
    uploaded_at     TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_knowledge_documents_category ON knowledge_documents (category);
CREATE INDEX IF NOT EXISTS idx_knowledge_documents_crop ON knowledge_documents (crop_code);
