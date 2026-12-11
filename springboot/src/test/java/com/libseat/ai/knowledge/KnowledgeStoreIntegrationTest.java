package com.libseat.ai.knowledge;

import com.libseat.entity.UserRole;
import com.libseat.exception.BusinessException;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import static org.assertj.core.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KnowledgeStoreIntegrationTest {
    PostgreSQLContainer<?> db;
    JdbcTemplate jdbc;
    KnowledgeStore store;
    AtomicInteger embedded = new AtomicInteger();
    AtomicBoolean fail = new AtomicBoolean();
    AtomicReference<String> fingerprint = new AtomicReference<>("model-v1");
    @BeforeAll void start() {
        db = new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                .withCreateContainerCmdModifier(cmd -> cmd.withName("libseat-test-knowledge-"+java.util.UUID.randomUUID().toString().substring(0,8)))
                .withInitScript("db/knowledge/01_knowledge.sql"); db.start();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()));
        EmbeddingModel model = new EmbeddingModel() {
            public EmbeddingResponse call(EmbeddingRequest request) {
                if (fail.get()) throw new IllegalStateException("fixture embedding failure");
                embedded.addAndGet(request.getInstructions().size());
                return new EmbeddingResponse(java.util.stream.IntStream.range(0, request.getInstructions().size())
                        .mapToObj(i -> { float[] vector = new float[1024]; vector[0] = 1; return new Embedding(vector, i); }).toList());
            }
            public float[] embed(Document document) { return embed(document.getText()); }
        };
        store = new KnowledgeStore(jdbc, model, fingerprint::get);
    }
    @BeforeEach void reset() {
        jdbc.update("update kb_state set active_id=null"); jdbc.update("delete from kb_vectors");
        jdbc.update("delete from kb_sections"); jdbc.update("delete from kb_generations");
        fail.set(false); fingerprint.set("model-v1"); embedded.set(0);
    }
    @AfterAll void stop() { if (db != null) db.stop(); }
    KnowledgeCatalog.Catalog catalog(String version, boolean includeAdmin) {
        var user = new KnowledgeCatalog.Section("user", "用户说明", "cancel", "取消规则", "USER", "GLOBAL", version, "用户取消规则正文" + version);
        var admin = new KnowledgeCatalog.Section("admin", "管理员说明", "private", "管理员审核流程", "ADMIN", "GLOBAL", version, "仅限管理员的内部说明");
        var sections = includeAdmin ? List.of(user, admin) : List.of(user);
        return new KnowledgeCatalog.Catalog(sections, sections.stream().flatMap(s -> KnowledgeCatalog.split(s).stream()).toList(), version + includeAdmin);
    }
    @Test void filteringHappensInPgvectorAndSourceReadingAlsoChecksRole() {
        store.sync(catalog("v1", true), false);
        assertThat(store.search("规则", UserRole.STUDENT, 0).sources()).extracting(KnowledgeEvidence.Source::sourceId).containsExactly("user");
        assertThat(store.search("规则", UserRole.TEACHER, 0).sources()).extracting(KnowledgeEvidence.Source::sourceId).containsExactly("user");
        assertThat(store.search("规则", UserRole.ADMIN, 0).sources()).hasSize(2);
        assertThatThrownBy(() -> store.section("admin", "private", "v1", UserRole.STUDENT)).isInstanceOf(BusinessException.class);
        assertThat(store.section("admin", "private", "v1", UserRole.ADMIN).body()).contains("仅限管理员");
    }
    @Test void bilingualPublicationPreservesOldLinksAndFiltersBeforeSelectingResults() {
        var published = new KnowledgeCatalog().load();
        var olderSections = published.sections().stream().filter(s -> !s.sourceId().startsWith("en-")).toList();
        var olderChunks = published.chunks().stream().filter(c -> !c.section().sourceId().startsWith("en-")).toList();
        store.sync(new KnowledgeCatalog.Catalog(olderSections, olderChunks, "previous"), false);
        var cancel = olderSections.stream().filter(s -> s.sectionId().equals("cancel-booking")).findFirst().orElseThrow();
        assertThat(store.search("Cancel", UserRole.STUDENT, 0, Locale.US).status()).isEqualTo("empty");
        assertThat(store.sync(published, false).get("reused")).isEqualTo(olderChunks.size());
        assertThat(store.section(cancel.sourceId(), cancel.sectionId(), cancel.version(), UserRole.STUDENT).body())
                .isEqualTo(cancel.body());
        assertThat(store.search("Cancel", UserRole.STUDENT, 0, Locale.US).sources()).isNotEmpty()
                .allSatisfy(source -> assertThat(source.sourceId()).isEqualTo("en-user-guide"));
        assertThat(store.search("取消", UserRole.ADMIN, 0).sources()).isNotEmpty()
                .noneSatisfy(source -> assertThat(source.sourceId()).startsWith("en-"));
        var englishAdmin = published.sections().stream()
                .filter(s -> s.sourceId().equals("en-admin-guide")).findFirst().orElseThrow();
        assertThatThrownBy(() -> store.section(englishAdmin.sourceId(), englishAdmin.sectionId(),
                englishAdmin.version(), UserRole.STUDENT)).isInstanceOf(BusinessException.class);
    }
    @Test void unchangedSyncReusesVectorsAndChangedGenerationReplacesDeletedSources() {
        store.sync(catalog("v1", true), false); int initial = embedded.get();
        assertThat(store.sync(catalog("v1", true), false).get("status")).isEqualTo("unchanged");
        assertThat(embedded.get()).isEqualTo(initial);
        var changed = store.sync(catalog("v1", false), false);
        assertThat(changed.get("reused")).isEqualTo(1);
        assertThat(embedded.get()).isEqualTo(initial);
        assertThat(store.search("规则", UserRole.ADMIN, 0).sources()).hasSize(1);
        assertThatThrownBy(() -> store.section("admin", "private", "v1", UserRole.ADMIN)).isInstanceOf(BusinessException.class);
        store.sync(catalog("v2", false), false);
        assertThatThrownBy(() -> store.section("user", "cancel", "v1", UserRole.STUDENT)).isInstanceOf(BusinessException.class);
        assertThat(store.section("user", "cancel", "v2", UserRole.STUDENT).body()).contains("v2");
    }
    @Test void liveAnalyticsKnowledgeIsIndexedInBothLanguagesWithAdministratorAcl() {
        var catalog=new KnowledgeCatalog().load();
        var sections=catalog.sections().stream().filter(s->Set.of("admin-analytics","metric-conventions","metric-attendance","metric-cancellation","metric-waitlist-process","metric-trends").contains(s.sectionId())).toList();
        var chunks=sections.stream().flatMap(s->KnowledgeCatalog.split(s).stream()).toList();
        store.sync(new KnowledgeCatalog.Catalog(sections,chunks,"live-analytics-fixture"),false);
        for(var section:sections)if(Set.of("metric-waitlist-process","metric-trends").contains(section.sectionId())) {
            assertThat(store.section(section.sourceId(),section.sectionId(),section.version(),UserRole.ADMIN).body()).contains(section.sectionId().equals("metric-trends")?"queryTrends":"WAITLIST_CONFIRM",section.sectionId().equals("metric-trends")?"weekly-online-v2":"RESERVATION_MATCH");
            assertThatThrownBy(()->store.section(section.sourceId(),section.sectionId(),section.version(),UserRole.STUDENT)).isInstanceOf(BusinessException.class);
        }
        for(var locale:List.of(Locale.SIMPLIFIED_CHINESE,Locale.US)){
            var result=store.search("online BUSY COMPLETE",UserRole.ADMIN,0,locale);
            assertThat(result.sources()).isNotEmpty().allMatch(source->source.sourceId().startsWith("en-")==Locale.US.equals(locale));
            assertThat(result.sources()).anyMatch(source->source.sectionId().equals("admin-analytics"));
            for(var source:result.sources())if(Set.of("admin-analytics","metric-conventions").contains(source.sectionId()))assertThat(store.section(source.sourceId(),source.sectionId(),source.version(),UserRole.ADMIN).body())
                    .contains("BUSY","COMPLETE");
            assertThat(store.search("online BUSY",UserRole.STUDENT,0,locale).sources()).isEmpty();
        }
    }
    @Test void failedBuildAndModelMismatchNeverReplacePublishedGeneration() {
        store.sync(catalog("v1", true), false); var before = store.active();
        fail.set(true);
        assertThatThrownBy(() -> store.sync(catalog("v2", true), true)).hasMessageContaining("fixture embedding failure");
        assertThat(store.active()).isEqualTo(before);
        fail.set(false); fingerprint.set("model-v2");
        assertThat(store.search("规则", UserRole.ADMIN, 0).status()).isEqualTo("unavailable");
        assertThatThrownBy(() -> store.sync(catalog("v1", true), false)).hasMessageContaining("rebuild");
        store.sync(catalog("v1", true), true);
        assertThat(store.active().fingerprint()).isEqualTo("model-v2");
    }
}
