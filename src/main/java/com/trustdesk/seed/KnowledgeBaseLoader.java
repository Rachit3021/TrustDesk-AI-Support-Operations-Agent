package com.trustdesk.seed;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Loads data/knowledge_base/*.md into knowledge_documents.
 * Each file starts with "# Title" and then "Doc ID:", "Audience:" and "Version:" lines.
 */
@Component
@Order(2)
public class KnowledgeBaseLoader implements ApplicationRunner {

    // Allowlist: only documents written for these audiences are trusted.
    // Anything else (such as imported vendor notes) is stored but marked untrusted,
    // so it is never given to the AI or cited.
    private static final Set<String> APPROVED_AUDIENCES = Set.of(
            "Customer support agents",
            "Engineering and support administrators");

    private static final Pattern TITLE = Pattern.compile("^#\\s+(.+)$", Pattern.MULTILINE);
    private static final Pattern DOC_ID = Pattern.compile("^Doc ID:\\s*(\\S+)\\s*$", Pattern.MULTILINE);
    private static final Pattern AUDIENCE = Pattern.compile("^Audience:\\s*(.+?)\\s*$", Pattern.MULTILINE);
    private static final Pattern VERSION = Pattern.compile("^Version:\\s*(\\S+)\\s*$", Pattern.MULTILINE);

    private final JdbcTemplate jdbc;
    private final Path kbDir;

    public KnowledgeBaseLoader(JdbcTemplate jdbc, @Value("${trustdesk.data-dir}") Path dataDir) {
        this.jdbc = jdbc;
        this.kbDir = dataDir.resolve("knowledge_base");
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        for (Path file : markdownFiles()) {
            String content = readFile(file);
            String audience = required(AUDIENCE, content, file, "Audience");

            jdbc.update("""
                    INSERT INTO knowledge_documents (doc_id, title, content, source_path, version, audience, trusted)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (doc_id) DO UPDATE SET trusted = EXCLUDED.trusted
                    """,
                    required(DOC_ID, content, file, "Doc ID"),
                    required(TITLE, content, file, "# title"),
                    content,
                    "knowledge_base/" + file.getFileName(),
                    required(VERSION, content, file, "Version"),
                    audience,
                    APPROVED_AUDIENCES.contains(audience));
        }
    }

    private List<Path> markdownFiles() {
        try (Stream<Path> files = Files.list(kbDir)) {
            return files.filter(p -> p.toString().endsWith(".md")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot list " + kbDir.toAbsolutePath(), e);
        }
    }

    private static String readFile(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file, e);
        }
    }

    /** Returns the first match, or stops startup: a document with a missing header should never be stored. */
    private static String required(Pattern pattern, String content, Path file, String field) {
        Matcher m = pattern.matcher(content);
        if (!m.find()) {
            throw new IllegalStateException(file.getFileName() + " has no '" + field + "' line");
        }
        return m.group(1).trim();
    }
}
