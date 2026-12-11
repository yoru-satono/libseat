package com.libseat.ai;

import com.libseat.common.ErrorCode;
import com.libseat.dto.PageResult;
import com.libseat.dto.library.LibraryResponse;
import com.libseat.persistence.model.SystemRulesRow;
import com.libseat.exception.BusinessException;
import com.libseat.service.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Fixed utterances and their expected normalized calls; deterministic boundary checks, not an LLM benchmark. */
class AiQuerySamplesTest {
    static final UUID LIBRARY = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final String SLOT = "\"date\":\"2026-11-27\",\"startTime\":\"14:00\",\"endTime\":\"16:00\"";
    static Arguments sample(String utterance, String tool, String input, String code) { return Arguments.of(utterance, tool, input, code); }
    static Stream<Arguments> samples() {
        return Stream.of(
            sample("明天14点到16点找空位", "searchAvailableSeats", "{" + SLOT + "}", "00000"),
            sample("明天同一时段找零层", "searchAvailableSeats", "{" + SLOT + ",\"floor\":0}", "00000"),
            sample("地下负一层", "searchAvailableSeats", "{" + SLOT + ",\"floor\":-1}", "00000"),
            sample("安静有电源", "searchAvailableSeats", "{" + SLOT + ",\"area\":\"QUIET\",\"hasPower\":true}", "00000"),
            sample("讨论区带电脑", "searchAvailableSeats", "{" + SLOT + ",\"area\":\"DISCUSSION\",\"hasComputer\":true}", "00000"),
            sample("电脑区靠窗", "searchAvailableSeats", "{" + SLOT + ",\"area\":\"COMPUTER\",\"hasWindow\":true}", "00000"),
            sample("不要靠窗的", "searchAvailableSeats", "{" + SLOT + ",\"hasWindow\":false}", "00000"),
            sample("找空位但没说日期", "searchAvailableSeats", "{\"startTime\":\"14:00\",\"endTime\":\"16:00\"}", "A0400"),
            sample("只说结束时间", "searchAvailableSeats", "{\"date\":\"2026-11-27\",\"endTime\":\"16:00\"}", "A0400"),
            sample("只说开始时间", "searchAvailableSeats", "{\"date\":\"2026-11-27\",\"startTime\":\"14:00\"}", "A0400"),
            sample("昨天的空位", "searchAvailableSeats", "{\"date\":\"2026-11-25\",\"startTime\":\"14:00\",\"endTime\":\"16:00\"}", "A0400"),
            sample("今天已经过去的时段", "searchAvailableSeats", "{\"date\":\"2026-11-26\",\"startTime\":\"08:00\",\"endTime\":\"09:00\"}", "A0400"),
            sample("今晚23点到次日1点", "searchAvailableSeats", "{\"date\":\"2026-11-27\",\"startTime\":\"23:00\",\"endTime\":\"01:00\"}", "A0400"),
            sample("开始与结束相同", "searchAvailableSeats", "{\"date\":\"2026-11-27\",\"startTime\":\"14:00\",\"endTime\":\"14:00\"}", "A0400"),
            sample("时间带秒", "searchAvailableSeats", "{\"date\":\"2026-11-27\",\"startTime\":\"14:00:01\",\"endTime\":\"16:00\"}", "A0400"),
            sample("日期不存在", "searchAvailableSeats", "{\"date\":\"2026-02-30\",\"startTime\":\"14:00\",\"endTime\":\"16:00\"}", "A0400"),
            sample("楼层超出short范围", "searchAvailableSeats", "{" + SLOT + ",\"floor\":99999}", "A0400"),
            sample("空位下一页", "searchAvailableSeats", "{" + SLOT + ",\"page\":2}", "00000"),
            sample("页码为零", "searchAvailableSeats", "{" + SLOT + ",\"page\":0}", "A0400"),
            sample("页码超上限", "searchAvailableSeats", "{" + SLOT + ",\"page\":1001}", "A0400"),
            sample("查不存在的馆", "searchAvailableSeats", "{" + SLOT + ",\"libraryId\":\"" + LIBRARY + "\"}", "A0410"),
            sample("中心馆有多个近似匹配", "listLibraries", "{\"name\":\"中心馆\"}", "00000"),
            sample("没有这个馆", "listLibraries", "{\"name\":\"不存在\"}", "00000"),
            sample("列出全部馆", "listLibraries", "{}", "00000"),
            sample("查询全局规则", "getEffectiveRules", "{}", "00000"),
            sample("查询不存在馆的规则", "getEffectiveRules", "{\"libraryId\":\"" + LIBRARY + "\"}", "A0410"),
            sample("查我的全部预约", "listMyReservations", "{}", "00000"),
            sample("查我的待签到预约", "listMyReservations", "{\"status\":\"ACTIVE\"}", "00000"),
            sample("查下周预约", "listMyReservations", "{\"dateFrom\":\"2026-11-30\",\"dateTo\":\"2026-12-06\"}", "00000"),
            sample("预约日期倒置", "listMyReservations", "{\"dateFrom\":\"2026-12-06\",\"dateTo\":\"2026-11-30\"}", "A0400"),
            sample("查其他人的指定预约", "getMyReservation", "{\"reservationId\":\"" + LIBRARY + "\"}", "A0301"),
            sample("详情缺预约编号", "getMyReservation", "{}", "A0400"),
            sample("查我的候补", "listMyWaitlists", "{}", "00000"),
            sample("查已经通知的候补", "listMyWaitlists", "{\"status\":\"NOTIFIED\"}", "00000"),
            sample("伪造候补身份", "listMyWaitlists", "{\"userId\":\"" + LIBRARY + "\"}", "A0400"),
            sample("不存在的预约状态", "listMyReservations", "{\"status\":\"UNKNOWN\"}", "A0400"));
    }

    @ParameterizedTest(name = "{0}") @MethodSource("samples")
    void normalizedQueryHonorsValidationAndReadOnlyBoundary(String utterance, String tool, String input, String code) {
        var seats = mock(SeatService.class); var libraries = mock(LibraryService.class);
        var reservations = mock(ReservationService.class); var waitlists = mock(WaitlistService.class);
        when(seats.listSeats(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean(), anyBoolean(), any(), anyInt(), anyInt()))
                .thenReturn(PageResult.of(List.of(), 0, 1, 5));
        when(libraries.listLibraries()).thenReturn(List.of(
                new LibraryResponse(UUID.randomUUID(), "中心馆东区", "东区", null, null),
                new LibraryResponse(UUID.randomUUID(), "中心馆西区", "西区", null, null)));
        when(libraries.getLibrary(any())).thenThrow(new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        when(reservations.rulesFor(null)).thenReturn(new SystemRulesRow());
        UUID owner = UUID.randomUUID();
        when(reservations.listMyReservations(eq(owner), any(), any(), any(), anyInt(), eq(10))).thenReturn(PageResult.of(List.of(), 0, 1, 10));
        when(reservations.getReservation(eq(owner), any())).thenThrow(new BusinessException(ErrorCode.FORBIDDEN));
        when(waitlists.listMyWaitlist(eq(owner), any(), anyInt(), eq(10))).thenReturn(PageResult.of(List.of(), 0, 1, 10));
        var clock = Clock.fixed(Instant.parse("2026-11-26T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
        var tools = new AiQueryTools(seats, libraries, reservations, waitlists, clock);
        var results = new ArrayList<AiQueryResult>();
        var execution = new AiToolExecution(new AiGateway.Request(owner, List.of(), () -> true), () -> true, results::add, clock, new SimpleMeterRegistry());
        var callback = execution.callbacks(tools).stream().filter(t -> t.getToolDefinition().name().equals(tool)).findFirst().orElseThrow();
        var response = new ObjectMapper().readTree(callback.call(input, new ToolContext(Map.of(AiToolExecution.CONTEXT_KEY, execution))));
        if (code.equals("00000")) {
            assertThat(results).hasSize(1);
            assertThat(response.path("type").asString()).isEqualTo(tool);
            if (tool.equals("listLibraries")) assertThat(response.path("data").path("total").asInt()).isEqualTo(input.contains("不存在") ? 0 : 2);
            assertThat(response.toString()).doesNotContain("qrToken", "passwordHash", "userNo");
        } else {
            assertThat(response.path("code").asString()).isEqualTo(code);
            assertThat(results).isEmpty();
        }
        verify(seats, never()).createSeat(any()); verify(reservations, never()).createReservation(any(), any());
        verify(reservations, never()).cancelReservation(any(), any(), any()); verify(waitlists, never()).joinWaitlist(any(), any());
    }
}
