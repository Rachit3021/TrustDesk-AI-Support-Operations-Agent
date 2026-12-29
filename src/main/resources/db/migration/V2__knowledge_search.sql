-- Full-text search over the knowledge base.
-- Postgres keeps search_vector up to date by itself whenever title or content changes.
-- Title words get weight A and content words weight B, so a match in the title ranks higher.
ALTER TABLE knowledge_documents
    ADD COLUMN search_vector tsvector
        GENERATED ALWAYS AS (
            setweight(to_tsvector('english', title), 'A') ||
            setweight(to_tsvector('english', content), 'B')
        ) STORED;

-- GIN index: maps each word to the documents that contain it, so @@ searches stay fast.
CREATE INDEX knowledge_documents_search_idx
    ON knowledge_documents USING GIN (search_vector);
