package com.trustdesk.knowledge;

/** A trusted policy document's full text, as given to the AI and shown when a citation is clicked. */
public record KnowledgeDocument(String docId, String title, String content) {
}
