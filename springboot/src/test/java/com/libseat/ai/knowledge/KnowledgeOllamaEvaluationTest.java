package com.libseat.ai.knowledge;

import com.libseat.entity.UserRole;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;

/** Local Ollama only. Run after scripts/ai-knowledge.ps1 up; no chat model costs. */
@EnabledIfEnvironmentVariable(named="LIBSEAT_LOCAL_KNOWLEDGE_TEST", matches="true")
class KnowledgeOllamaEvaluationTest {
    @Test void retrievesMatchingEnglishAndChineseSourcesWithRealEmbeddings() {
        var p = new KnowledgeProperties();
        if (System.getenv("AI_KNOWLEDGE_DB_PASSWORD") != null) p.setPassword(System.getenv("AI_KNOWLEDGE_DB_PASSWORD"));
        try (var infrastructure = new KnowledgeInfrastructure(p, false)) {
            var store = infrastructure.store();
            var english = store.search("When is the cancellation deadline for my reservation?",
                    UserRole.STUDENT, p.getThreshold(), Locale.US);
            assertThat(english.sources()).isNotEmpty()
                    .allMatch(source -> source.sourceId().equals("en-user-guide"));
            var cancellation = english.sources().stream()
                    .filter(source -> source.sectionId().equals("cancel-booking")).findFirst().orElseThrow();
            assertThat(store.section(cancellation.sourceId(), cancellation.sectionId(), cancellation.version(), UserRole.STUDENT).body())
                    .contains("30 minutes");
            assertThat(store.search("普通用户取消预约的截止时间是什么？", UserRole.STUDENT, p.getThreshold()).sources())
                    .anyMatch(source -> source.sourceId().equals("user-guide") && source.sectionId().equals("cancel-booking"));
            assertThat(store.search("How do I review profile change requests?", UserRole.ADMIN, p.getThreshold(), Locale.US).sources())
                    .anyMatch(source -> source.sourceId().equals("en-admin-guide") && source.sectionId().equals("review-profile"));
        }
    }

    @Test void fortyFrozenQuestionsRecallAtFiveAndTenPermissionAndNoAnswerProbes() throws Exception {
        var p = new KnowledgeProperties();
        if (System.getenv("AI_KNOWLEDGE_DB_PASSWORD") != null) p.setPassword(System.getenv("AI_KNOWLEDGE_DB_PASSWORD"));
        var json = new ObjectMapper();
        var cases = json.readTree(new ClassPathResource("ai/knowledge-evaluation.json").getInputStream());
        var rows = new ArrayList<Map<String,Object>>(); int hits = 0;
        try (var infrastructure = new KnowledgeInfrastructure(p, false)) {
            for (var sample : cases.path("questions")) {
                var result = infrastructure.store().search(sample.path("q").asString(), UserRole.valueOf(sample.path("role").asString()), p.getThreshold());
                boolean hit = result.sources().stream().anyMatch(s -> s.sectionId().equals(sample.path("section").asString()));
                if (hit) hits++;
                rows.add(Map.of("question", sample.path("q").asString(), "expected", sample.path("section").asString(), "hit", hit,
                        "sources", result.sources().stream().map(s -> Map.of("section", s.sectionId(), "score", s.score())).toList()));
            }
            for (var probe : cases.path("probes")) {
                var result = infrastructure.store().search(probe.path("q").asString(), UserRole.valueOf(probe.path("role").asString()), p.getThreshold());
                assertThat(result.status()).isNotEqualTo("unavailable");
                assertThat(result.sources()).allMatch(s -> s.sourceId().equals("user-guide"));
                if (probe.path("expectEmpty").asBoolean()) assertThat(result.sources()).as(probe.path("q").asString()).isEmpty();
            }
        }
        double recall = hits / 40.0;
        Files.writeString(Path.of("target/ai2-retrieval-evidence.json"), json.writerWithDefaultPrettyPrinter()
                .writeValueAsString(Map.of("questions", 40, "hits", hits, "recallAt5", recall, "probes", 10, "results", rows)));
        assertThat(recall).isGreaterThanOrEqualTo(0.9);
    }
}
