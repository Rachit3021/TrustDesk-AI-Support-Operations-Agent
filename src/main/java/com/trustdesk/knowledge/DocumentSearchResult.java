package com.trustdesk.knowledge;

/**
 * One search hit. snippet is the best-matching part of the document, with matched words in **bold**.
 * score is the ts_rank value: only useful for comparing hits from the same search.
 */
public record DocumentSearchResult(String docId, String title, String snippet, double score) {
}
