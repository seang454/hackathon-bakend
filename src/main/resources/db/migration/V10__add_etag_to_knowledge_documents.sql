-- Flyway V10: Track MinIO object ETag for idempotent automatic PDF -> pgvector syncing

ALTER TABLE knowledge_documents
    ADD COLUMN IF NOT EXISTS storage_etag VARCHAR(128);

CREATE UNIQUE INDEX IF NOT EXISTS uq_knowledge_documents_bucket_key
    ON knowledge_documents (storage_bucket, storage_key)
    WHERE storage_key IS NOT NULL;
