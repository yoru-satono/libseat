package com.libseat.ai.report;

import java.time.*;
import java.util.*;
import jakarta.validation.constraints.NotNull;

public record AiReportView(UUID id,Request query,String status,ReportContent.Document document,ReportContent.Selection selection,
        String provider,String model,String promptVersion,String templateVersion,int inputTokens,int outputTokens,boolean usageKnown,
        long durationMs,String failureCode,String failureMessage,Instant createdAt,Instant completedAt,
        List<String> summary,List<String> highlights,List<String> suggestions,String locale) {
    public record Request(@NotNull UUID requestId,LocalDate weekStart,UUID libraryId,Integer floor,String area) {}
}
