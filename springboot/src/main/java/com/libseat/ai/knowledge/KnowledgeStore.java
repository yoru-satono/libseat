package com.libseat.ai.knowledge;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.entity.UserRole;
import com.libseat.exception.BusinessException;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Dedicated knowledge database. Each search pins a published generation before filtering in SQL. */
public class KnowledgeStore {
    public record Generation(UUID id, String fingerprint, String manifestHash) {}
    public record SectionView(String sourceId, String sectionId, String title, String heading, String version, String body) {}
    private final JdbcTemplate jdbc;
    private final PgVectorStore vectors;
    private final Supplier<String> fingerprint;
    private final ObjectMapper json = new ObjectMapper();
    public KnowledgeStore(JdbcTemplate jdbc, EmbeddingModel embeddings, Supplier<String> fingerprint) {
        this.jdbc = jdbc; this.fingerprint = fingerprint;
        this.vectors = PgVectorStore.builder(jdbc, embeddings).vectorTableName("kb_vectors").dimensions(1024)
                .initializeSchema(false).vectorTableValidationsEnabled(false).maxDocumentBatchSize(4).build();
    }
    public Generation active() {
        var rows = jdbc.query("select g.id,g.fingerprint,g.manifest_hash from kb_state s join kb_generations g on g.id=s.active_id where s.id=1",
                (r, i) -> new Generation(r.getObject(1, UUID.class), r.getString(2), r.getString(3)));
        return rows.isEmpty() ? null : rows.getFirst();
    }
    public KnowledgeEvidence search(String query, UserRole role, double threshold) {
        return search(query, role, threshold, Messages.DEFAULT_LOCALE);
    }

    public KnowledgeEvidence search(String query, UserRole role, double threshold, java.util.Locale locale) {
        var generation = active();
        if (generation == null || !generation.fingerprint().equals(fingerprint.get())) return KnowledgeEvidence.unavailable();
        String audience = role == UserRole.ADMIN ? "audience in ['USER','ADMIN']" : "audience == 'USER'";
        String language = java.util.Locale.US.equals(locale)
                ? "sourceId in ['en-user-guide','en-admin-guide','en-metrics-guide']"
                : "sourceId != 'en-user-guide' && sourceId != 'en-admin-guide' && sourceId != 'en-metrics-guide'";
        var documents = vectors.similaritySearch(SearchRequest.builder().query(query).topK(20).similarityThreshold(threshold)
                .filterExpression("generation == '" + generation.id() + "' && scope == 'GLOBAL' && (" + audience + ") && (" + language + ")").build());
        var selected = new LinkedHashMap<String, KnowledgeEvidence.Source>();
        for (Document document : documents) {
            var m = document.getMetadata();
            String source = (String)m.get("sourceId"), section = (String)m.get("sectionId"), version = (String)m.get("version");
            String key = source + "/" + section;
            if (selected.containsKey(key)) continue;
            selected.put(key, new KnowledgeEvidence.Source(selected.size() + 1, source, section, (String)m.get("title"),
                    (String)m.get("heading"), version, document.getText(),
                    "/ai/knowledge/" + source + "/" + section + "?version=" + version,
                    document.getScore() == null ? 0 : document.getScore()));
            if (selected.size() == 5) break;
        }
        return new KnowledgeEvidence(selected.isEmpty() ? "empty" : "available", generation.id().toString(), List.copyOf(selected.values()));
    }
    public SectionView section(String source, String section, String version, UserRole role) {
        var rows = jdbc.query("""
                select k.title,k.heading,k.body from kb_sections k join kb_state s on s.active_id=k.generation
                where s.id=1 and k.source_id=? and k.section_id=? and k.version=? and (k.audience='USER' or ?)
                """, (r, i) -> new SectionView(source, section, r.getString(1), r.getString(2), version, r.getString(3)),
                source, section, version, role == UserRole.ADMIN);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("knowledgeStore.message"));
        return rows.getFirst();
    }
    public Map<String, Object> sync(KnowledgeCatalog.Catalog catalog, boolean rebuild) {
        // Keep a day of retired generations for in-flight searches; never prune the active snapshot.
        jdbc.update("delete from kb_vectors v using kb_generations g where v.metadata->>'generation'=g.id::text and g.created_at < now()-interval '1 day' and g.id not in (select active_id from kb_state where active_id is not null)");
        jdbc.update("delete from kb_sections s using kb_generations g where s.generation=g.id and g.created_at < now()-interval '1 day' and g.id not in (select active_id from kb_state where active_id is not null)");
        jdbc.update("delete from kb_generations g where g.created_at < now()-interval '1 day' and g.id not in (select active_id from kb_state where active_id is not null)");
        String modelFingerprint = fingerprint.get();
        var old = active();
        if (old != null && !old.fingerprint().equals(modelFingerprint) && !rebuild)
            throw new IllegalStateException("Embedding model or splitter changed; run rebuild");
        if (old != null && old.manifestHash().equals(catalog.hash()) && !rebuild)
            return Map.of("status", "unchanged", "generation", old.id().toString(), "embedded", 0);
        UUID generation = UUID.randomUUID();
        jdbc.update("insert into kb_generations(id,fingerprint,manifest_hash) values(?,?,?)", generation, modelFingerprint, catalog.hash());
        int embedded = 0, reused = 0;
        try {
            for (var section : catalog.sections()) jdbc.update("""
                    insert into kb_sections(generation,source_id,section_id,title,heading,version,audience,body) values(?,?,?,?,?,?,?,?)
                    """, generation, section.sourceId(), section.sectionId(), section.title(), section.heading(), section.version(), section.audience(), section.body());
            var existing = new HashMap<String, UUID>();
            if (old != null && !rebuild) jdbc.query("select id,metadata->>'chunkHash' from kb_vectors where metadata->>'generation'=?",
                    (org.springframework.jdbc.core.RowCallbackHandler) r -> existing.putIfAbsent(r.getString(2), r.getObject(1, UUID.class)), old.id().toString());
            for (var chunk : catalog.chunks()) {
                var s = chunk.section();
                Map<String, Object> metadata = Map.of("generation", generation.toString(), "sourceId", s.sourceId(),
                        "sectionId", s.sectionId(), "title", s.title(), "heading", s.heading(), "version", s.version(),
                        "audience", s.audience(), "scope", s.scope(), "chunkHash", chunk.hash());
                UUID previous = existing.get(chunk.hash());
                if (previous != null) {
                    jdbc.update("insert into kb_vectors(id,content,metadata,embedding) select ?,content,?::jsonb,embedding from kb_vectors where id=?",
                            UUID.randomUUID(), json.writeValueAsString(metadata), previous); reused++;
                } else {
                    vectors.add(List.of(new Document(UUID.randomUUID().toString(), chunk.text(), metadata))); embedded++;
                }
            }
            var transaction = new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getDataSource())));
            transaction.executeWithoutResult(status -> {
                UUID current = jdbc.queryForObject("select active_id from kb_state where id=1 for update", UUID.class);
                if (!Objects.equals(current, old == null ? null : old.id())) throw new IllegalStateException("Index changed concurrently; retry sync");
                jdbc.update("update kb_state set active_id=? where id=1", generation);
            });
            // Published old generations remain available to already-running snapshot searches.
            return Map.of("status", "published", "generation", generation.toString(), "embedded", embedded, "reused", reused,
                    "sections", catalog.sections().size(), "chunks", catalog.chunks().size());
        } catch (RuntimeException error) {
            jdbc.update("delete from kb_vectors where metadata->>'generation'=?", generation.toString());
            jdbc.update("delete from kb_sections where generation=?", generation);
            jdbc.update("delete from kb_generations where id=?", generation);
            throw error;
        }
    }
}
