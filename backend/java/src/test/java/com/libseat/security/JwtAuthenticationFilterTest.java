package com.libseat.security;

import com.libseat.common.ErrorCode;
import com.libseat.entity.*;
import com.libseat.persistence.mapper.UserMapper;
import com.libseat.persistence.model.UserRow;
import com.libseat.service.JwtService;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class JwtAuthenticationFilterTest {
    final JwtService jwt=mock(JwtService.class);
    final UserMapper users=mock(UserMapper.class);
    final JwtAuthenticationFilter filter=new JwtAuthenticationFilter(jwt,users);
    final UUID id=UUID.randomUUID();
    @AfterEach void clear() {SecurityContextHolder.clearContext();}
    MockHttpServletRequest request() {
        var request=new MockHttpServletRequest();request.addHeader("Authorization","Bearer fixture");return request;
    }
    void authenticate(MockHttpServletRequest request) throws Exception {
        filter.doFilter(request,new MockHttpServletResponse(),new MockFilterChain());
    }
    UserRow user(UserRole role,UserStatus status) {
        var row=new UserRow();row.setId(id);row.setRole(role);row.setStatus(status);return row;
    }
    @Test void sameTokenUsesCurrentDatabaseRoleOnEachRequest() throws Exception {
        when(jwt.extractUserId("fixture")).thenReturn(id);
        when(users.findById(id)).thenReturn(Optional.of(user(UserRole.ADMIN,UserStatus.ACTIVE)),Optional.of(user(UserRole.STUDENT,UserStatus.ACTIVE)));
        authenticate(request());assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities()).extracting("authority").containsExactly("ROLE_ADMIN");
        SecurityContextHolder.clearContext();authenticate(request());
        var auth=SecurityContextHolder.getContext().getAuthentication();assertThat(auth.getPrincipal()).isInstanceOf(UserRow.class);assertThat(auth.getAuthorities()).extracting("authority").containsExactly("ROLE_STUDENT");
    }
    @Test void lockedAccountCannotAuthenticate() throws Exception {
        when(jwt.extractUserId("fixture")).thenReturn(id);when(users.findById(id)).thenReturn(Optional.of(user(UserRole.STUDENT,UserStatus.LOCKED)));
        var request=request();authenticate(request);assertThat(request.getAttribute(JwtAuthenticationFilter.ATTR_JWT_ERROR)).isEqualTo(ErrorCode.ACCOUNT_LOCKED);assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
    @Test void refreshTokenIsRejectedBeforeAccountLookup() throws Exception {
        when(jwt.isRefreshToken("fixture")).thenReturn(true);var request=request();authenticate(request);
        assertThat(request.getAttribute(JwtAuthenticationFilter.ATTR_JWT_ERROR)).isEqualTo(ErrorCode.TOKEN_INVALID);verifyNoInteractions(users);
    }
    @Test void deletedAccountCannotAuthenticate() throws Exception {
        when(jwt.extractUserId("fixture")).thenReturn(id);when(users.findById(id)).thenReturn(Optional.empty());authenticate(request());assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
}
