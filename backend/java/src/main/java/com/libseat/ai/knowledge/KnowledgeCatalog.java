package com.libseat.ai.knowledge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.ObjectMapper;

/** Only the explicit, reviewed classpath catalog is eligible for ingestion. */
public final class KnowledgeCatalog {
    public static final String SPLITTER_VERSION = "paragraph-600-overlap-100-v1";
    public record Source(String id, String title, String audience, String scope, String file) {}
    public record Section(String sourceId, String title, String sectionId, String heading, String audience,
            String scope, String version, String body) {}
    public record Chunk(Section section, String text, String hash) {}
    public record Catalog(List<Section> sections, List<Chunk> chunks, String hash) {}
    private static final Pattern HEADING = Pattern.compile("(?m)^## ([a-z0-9-]+) \\| (.+)\\r?$");

    public Catalog load() {
        try {
            var json = new ObjectMapper();
            var entries = new ArrayList<>(List.of(json.readValue(read("catalog.json"), Source[].class)));
            entries.addAll(List.of(json.readValue(read("catalog-en-US.json"), Source[].class)));
            var sections = new ArrayList<Section>();
            var sourceIds = new HashSet<String>();
            var hashes = new StringBuilder(SPLITTER_VERSION);
            for (var source : entries) {
                if (!source.id().matches("[a-z0-9-]+") || !sourceIds.add(source.id())
                        || !Set.of("USER", "ADMIN").contains(source.audience()) || !"GLOBAL".equals(source.scope())
                        || !source.file().matches("[a-z0-9-]+\\.md")) throw new IllegalArgumentException("Invalid knowledge manifest");
                String body = read(source.file());
                String version = hash(json.writeValueAsString(source) + body);
                hashes.append(source.id()).append(version);
                sections.addAll(parse(source, body, version));
            }
            var chunks = sections.stream().flatMap(s -> split(s).stream()).toList();
            return new Catalog(List.copyOf(sections), chunks, hash(hashes.toString()));
        } catch (java.io.IOException error) { throw new IllegalStateException("Cannot load knowledge catalog", error); }
    }
    static List<Section> parse(Source source, String text, String version) {
        var matcher = HEADING.matcher(text);
        var sections = new ArrayList<Section>();
        var ids = new HashSet<String>();
        String id = null, heading = null; int start = 0;
        while (matcher.find()) {
            if (id != null) sections.add(section(source, id, heading, version, text.substring(start, matcher.start())));
            id = matcher.group(1); heading = matcher.group(2).trim(); start = matcher.end();
            if (!ids.add(id)) throw new IllegalArgumentException("Duplicate knowledge section");
        }
        if (id != null) sections.add(section(source, id, heading, version, text.substring(start)));
        if (sections.isEmpty()) throw new IllegalArgumentException("Knowledge source has no sections");
        return List.copyOf(sections);
    }
    private static Section section(Source source, String id, String heading, String version, String body) {
        if (body.isBlank()) throw new IllegalArgumentException("Empty knowledge section");
        return new Section(source.id(), source.title(), id, heading, source.audience(), source.scope(), version, body.trim());
    }
    static List<Chunk> split(Section section) {
        var chunks = new ArrayList<Chunk>();
        String body = section.body();
        for (int start = 0; start < body.length();) {
            int end = Math.min(start + 600, body.length());
            if (end < body.length()) {
                int paragraph = body.lastIndexOf("\n\n", end);
                if (paragraph > start + 300) end = paragraph;
            }
            String text = section.title() + " / " + section.heading() + "\n" + body.substring(start, end).trim();
            chunks.add(new Chunk(section, text, hash(text)));
            if (end == body.length()) break;
            start = Math.max(start + 1, end - 100);
        }
        return chunks;
    }
    public static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private String read(String file) throws java.io.IOException {
        return new ClassPathResource("ai/knowledge/" + file).getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
