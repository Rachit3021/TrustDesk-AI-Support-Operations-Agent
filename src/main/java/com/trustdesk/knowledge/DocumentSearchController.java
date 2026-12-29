package com.trustdesk.knowledge;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/api/documents")
public class DocumentSearchController {

    static final int MAX_LIMIT = 10;

    private final KnowledgeSearchRepository repository;

    public DocumentSearchController(KnowledgeSearchRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/search")
    public List<DocumentSearchResult> search(@RequestParam(required = false) String q,
                                             @RequestParam(defaultValue = "3") int limit) {
        if (q == null || q.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Query parameter 'q' must not be blank");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Query parameter 'limit' must be between 1 and " + MAX_LIMIT);
        }
        return repository.search(q, limit);
    }

    /**
     * One policy document, for a citation click. An untrusted document gets the same 404 as one that doesn't exist,
     * so this API doesn't even confirm that it is stored.
     */
    @GetMapping("/{docId}")
    public KnowledgeDocument document(@PathVariable String docId) {
        return repository.findTrusted(List.of(docId)).stream().findFirst().orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "No trusted document with that id"));
    }
}
