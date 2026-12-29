package com.trustdesk.knowledge;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/** Keyword search over trusted knowledge documents, using PostgreSQL full-text search. */
@Repository
public class KnowledgeSearchRepository {

    // How it works:
    // 1. plainto_tsquery turns free text into stemmed words joined with AND:
    //    "damaged earbuds" -> 'damag' & 'earbud'
    // 2. We swap & for | so a document matches if it has ANY of the words.
    //    With AND, a whole ticket never matches: no document contains every word in it.
    // 3. ts_rank scores documents with more (and title-weighted) matches higher.
    // 4. "trusted = true" is part of the SQL, so untrusted documents never leave the database.
    private static final String SEARCH_SQL = """
            SELECT doc_id,
                   title,
                   ts_headline('english', content, q.query,
                               'StartSel=**, StopSel=**, MaxFragments=2, MaxWords=20, MinWords=8, FragmentDelimiter=" ... "') AS snippet,
                   ts_rank(search_vector, q.query) AS score
            FROM knowledge_documents,
                 (SELECT replace(plainto_tsquery('english', ?)::text, '&', '|')::tsquery AS query) q
            WHERE trusted = true
              AND search_vector @@ q.query
            ORDER BY score DESC, doc_id
            LIMIT ?
            """;

    private final JdbcTemplate jdbc;

    public KnowledgeSearchRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<DocumentSearchResult> search(String text, int limit) {
        return jdbc.query(SEARCH_SQL,
                (rs, rowNum) -> new DocumentSearchResult(
                        rs.getString("doc_id"),
                        rs.getString("title"),
                        rs.getString("snippet"),
                        rs.getDouble("score")),
                text, limit);
    }

    /**
     * Full text of the given documents, in the order given. Checks trusted = true again,
     * so an untrusted ID can never be turned into document text, whoever passes it in.
     */
    public List<KnowledgeDocument> findTrusted(List<String> docIds) {
        if (docIds.isEmpty()) {
            return List.of();
        }
        List<KnowledgeDocument> found = jdbc.query("""
                        SELECT doc_id, title, content FROM knowledge_documents
                        WHERE trusted = true AND doc_id = ANY (?)
                        """,
                (rs, rowNum) -> new KnowledgeDocument(rs.getString("doc_id"), rs.getString("title"), rs.getString("content")),
                (Object) docIds.toArray(String[]::new));
        return docIds.stream()
                .flatMap(id -> found.stream().filter(d -> d.docId().equals(id)))
                .toList();
    }
}
