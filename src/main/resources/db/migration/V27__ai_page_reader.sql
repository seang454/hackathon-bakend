-- Khmer PDFs and scans: the AI looks at pictures of the pages and writes them in English, because their stored text is
-- missing or scrambled. Each page is read once.
CREATE TABLE ai_page_reads (
    document_id BIGINT NOT NULL REFERENCES knowledge_documents(id) ON DELETE CASCADE,
    page INT NOT NULL CHECK (page > 0),
    -- Empty when the page holds no text, for example a photo.
    text_en TEXT NOT NULL,
    read_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (document_id, page)
);

-- Pages sent to the AI per day, also when it gave no answer: those cost too.
CREATE TABLE ai_page_budget (
    day DATE PRIMARY KEY,
    pages INT NOT NULL
);

ALTER TABLE knowledge_documents
    ADD COLUMN ai_note VARCHAR(300),
    ADD COLUMN ai_failures INT NOT NULL DEFAULT 0;
