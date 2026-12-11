package com.libseat.ai.report;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class ReportSelectionTest {
    final ObjectMapper json=new ObjectMapper();
    final ReportContent.Document d=new ReportContent.Document(json.createObjectNode(),List.of(),List.of(new ReportContent.Fact("F01","发布状态"),new ReportContent.Fact("M01","根预约数：84"),new ReportContent.Fact("D01","变化：+4")),List.of(),List.of("REVIEW_DATA_QUALITY"));
    @Test void knownFactsAreRenderedFromServerTextOnly(){var s=ReportContent.validate(json.readTree("{\"summaryFactIds\":[\"M01\"],\"changeFactIds\":[\"D01\"],\"suggestions\":[\"REVIEW_DATA_QUALITY\"]}"),d);assertThat(ReportContent.statements(d,s.summaryFactIds())).containsExactly("[M01] 根预约数：84");}
    @Test void onlineQualityWarningsNeverOfferPublicationChecksOrDuplicateSuggestions(){
        var evidence=json.readTree("""
            {"metadata":{"contractVersion":"online-v1"},"comparable":false,
             "current":{"periodStatus":"COMPLETE","quality":{"status":"WARN"},"summary":{},"daily":[]},
             "previous":{"periodStatus":"COMPLETE","quality":{"status":"PASS"},"summary":{},"daily":[]},"changes":{}}
            """);
        assertThat(ReportContent.buildV2(evidence).allowedSuggestions()).containsExactly("REVIEW_DATA_QUALITY");
    }
    @Test void malformedModelJsonIsClassifiedAsInvalidOutputWithoutRetry(){
        var model=org.mockito.Mockito.mock(org.springframework.ai.chat.model.ChatModel.class);
        org.mockito.Mockito.when(model.getOptions()).thenReturn(org.springframework.ai.chat.prompt.ChatOptions.builder().model("fixture").build());
        org.mockito.Mockito.when(model.stream(org.mockito.ArgumentMatchers.any(org.springframework.ai.chat.prompt.Prompt.class))).thenReturn(reactor.core.publisher.Flux.just(new org.springframework.ai.chat.model.ChatResponse(List.of(new org.springframework.ai.chat.model.Generation(new org.springframework.ai.chat.messages.AssistantMessage("{invalid"))))));
        var beans=new org.springframework.beans.factory.support.DefaultListableBeanFactory();beans.registerSingleton("model",model);
        var writer=new AiReportWriter(beans.getBeanProvider(org.springframework.ai.chat.model.ChatModel.class));
        assertThatThrownBy(() -> writer.write(d,java.time.Duration.ofSeconds(2))).isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid report selection");
        org.mockito.Mockito.verify(model,org.mockito.Mockito.times(1)).stream(org.mockito.ArgumentMatchers.any(org.springframework.ai.chat.prompt.Prompt.class));
    }
    @Test void modernFactsAreScopedToReportAndRejectInapplicableSuggestions(){
        var evidence=json.readTree("{\"reportId\":\"one\",\"metadata\":{},\"current\":{\"summary\":{},\"daily\":[]},\"previous\":{\"summary\":{},\"daily\":[]}}");
        var first=ReportContent.buildV2(evidence);((tools.jackson.databind.node.ObjectNode)evidence).put("reportId","two");
        var second=ReportContent.buildV2(evidence);
        assertThat(first.facts()).extracting(ReportContent.Fact::id).doesNotContainAnyElementsOf(second.facts().stream().map(ReportContent.Fact::id).toList());
        var selection=new ReportContent.Selection(List.of(first.facts().getFirst().id()),List.of(),List.of("REVIEW_DATA_QUALITY"));
        assertThat(ReportContent.validate(json.valueToTree(selection),first)).isEqualTo(selection);
        assertThatThrownBy(()->ReportContent.validate(json.valueToTree(selection),second)).isInstanceOf(IllegalArgumentException.class);
        for(String suggestion:List.of("CHECK_WAITLIST","CHECK_NOSHOW","CHECK_PUBLICATION"))assertThatThrownBy(()->ReportContent.validate(json.valueToTree(new ReportContent.Selection(selection.summaryFactIds(),List.of(),List.of(suggestion))),first)).isInstanceOf(IllegalArgumentException.class);
    }
    @ParameterizedTest @ValueSource(strings={
            "{\"summaryFactIds\":[\"UNKNOWN\"],\"changeFactIds\":[],\"suggestions\":[\"REVIEW_DATA_QUALITY\"]}",
            "{\"summaryFactIds\":[\"M01\",\"M01\"],\"changeFactIds\":[],\"suggestions\":[\"REVIEW_DATA_QUALITY\"]}",
            "{\"summaryFactIds\":[\"D01\"],\"changeFactIds\":[],\"suggestions\":[\"REVIEW_DATA_QUALITY\"]}",
            "{\"summaryFactIds\":[\"M01\"],\"changeFactIds\":[\"F01\"],\"suggestions\":[\"REVIEW_DATA_QUALITY\"]}",
            "{\"summaryFactIds\":[\"M01\"],\"changeFactIds\":[],\"suggestions\":[\"CHECK_PUBLICATION\"]}",
            "{\"summaryFactIds\":[],\"changeFactIds\":[],\"suggestions\":[\"REVIEW_DATA_QUALITY\"]}",
            "{\"summaryFactIds\":[\"M01\"],\"changeFactIds\":[],\"suggestions\":[\"REVIEW_DATA_QUALITY\"],\"text\":\"999\"}",
            "{\"summaryFactIds\":[123],\"changeFactIds\":[],\"suggestions\":[\"REVIEW_DATA_QUALITY\"]}"})
    void unsafeSelectionsFail(String sample){assertThatThrownBy(() -> ReportContent.validate(json.readTree(sample),d)).isInstanceOf(IllegalArgumentException.class);}
}
