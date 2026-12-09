package com.libseat.analytics.online;
import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class ResourceSamplerTest {
 @Test void missingCountersAreExplicitAndReadableCountersRemainRaw(@TempDir Path directory)throws Exception {
  assertThat(ResourceSampler.file(directory.resolve("missing").toString())).startsWith("UNAVAILABLE:");
  var file=directory.resolve("counter");Files.writeString(file,"cpu 1 2 3 4\n");assertThat(ResourceSampler.file(file.toString())).isEqualTo("cpu 1 2 3 4\n");
 }
}
