-- When the AI is down, the safety rules can triage a dangerous ticket, but nobody has read the customer's mood.
-- NULL means "unknown". It is never guessed.
ALTER TABLE triage_results ALTER COLUMN sentiment DROP NOT NULL;
