package com.libseat.ai.knowledge;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class KnowledgeCatalogTest {
    @Test void reviewedCatalogHasStableUniqueVersionsAndExplicitAudiences() {
        var catalog = new KnowledgeCatalog().load();
        assertThat(catalog.sections()).hasSize(32);
        assertThat(catalog.hash()).isEqualTo(new KnowledgeCatalog().load().hash());
        assertThat(catalog.sections()).allSatisfy(s -> {
            assertThat(s.scope()).isEqualTo("GLOBAL"); assertThat(s.version()).hasSize(64);
            assertThat(s.audience()).isIn("USER", "ADMIN");
        });
        assertThat(catalog.sections()).filteredOn(s -> s.audience().equals("USER")).hasSize(19);
    }
    @Test void longParagraphsAreBoundedAndOverlapWhileVersionsChangeWithContent() {
        var source = new KnowledgeCatalog.Source("test", "测试", "USER", "GLOBAL", "test.md");
        var sections = KnowledgeCatalog.parse(source, "## long | 长段\n" + "文".repeat(1500), "v1");
        var chunks = KnowledgeCatalog.split(sections.getFirst());
        assertThat(chunks).hasSize(3);
        assertThat(chunks).allSatisfy(c -> assertThat(c.text().substring(c.text().indexOf('\n')+1).length()).isLessThanOrEqualTo(600));
        assertThat(KnowledgeCatalog.hash("旧内容")).isNotEqualTo(KnowledgeCatalog.hash("新内容"));
        assertThatThrownBy(() -> KnowledgeCatalog.parse(source, "## dup | 一\n正文\n## dup | 二\n正文", "v1"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
