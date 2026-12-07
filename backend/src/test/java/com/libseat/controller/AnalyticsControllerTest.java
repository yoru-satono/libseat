package com.libseat.controller;

import com.libseat.config.SecurityConfig;
import com.libseat.security.JwtAuthenticationFilter;
import com.libseat.service.AnalyticsService;
import com.libseat.service.JwtService;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AnalyticsController.class)
@Import({SecurityConfig.class,JwtAuthenticationFilter.class})
class AnalyticsControllerTest extends ControllerTestBase {
    @Autowired MockMvc mvc;
    @MockitoBean com.libseat.analytics.AnalyticsFacade service;
    @MockitoBean JwtService jwt;
    @MockitoBean com.libseat.repository.UserRepository users;

    @Test void adminCanRead() throws Exception {
        when(service.filters(org.mockito.ArgumentMatchers.any())).thenReturn(Map.of("libraries",java.util.List.of()));
        mvc.perform(get("/v1/admin/analytics/filters").with(authentication(adminAuth())))
            .andExpect(jsonPath("$.code").value("00000")).andExpect(jsonPath("$.data.libraries").isArray());
    }
    @Test void ordinaryUserCannotRead() throws Exception {
        mvc.perform(get("/v1/admin/analytics/filters").with(authentication(userAuth()))).andExpect(jsonPath("$.code").value("A0301"));
    }
    @Test void anonymousCannotRead() throws Exception {
        mvc.perform(get("/v1/admin/analytics/filters")).andExpect(jsonPath("$.code").value("A0100"));
    }
    @Test void malformedDateCannotRead() throws Exception {
        mvc.perform(get("/v1/admin/analytics/dashboard?dateFrom=wrong&dateTo=2026-11-22").with(authentication(adminAuth())))
            .andExpect(jsonPath("$.code").value("A0402"));
    }
}
