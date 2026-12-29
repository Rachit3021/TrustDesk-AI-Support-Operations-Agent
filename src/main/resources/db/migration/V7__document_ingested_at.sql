-- When each knowledge document was last loaded from its file (the brief's data model asks for it).
ALTER TABLE knowledge_documents ADD COLUMN ingested_at TIMESTAMPTZ NOT NULL DEFAULT now();
