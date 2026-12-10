package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;

import com.libseat.common.ErrorCode;
import com.libseat.dto.user.*;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {
    @Mock com.libseat.persistence.query.AccountQueries reads;


    @Mock UserMapper userRepository;
    @Mock UserChangeRequestMapper changeRequestRepository;
    @Mock PasswordEncoder passwordEncoder;
    @Mock com.libseat.persistence.mapper.EmailTokenMapper emailTokenRepository;
    @Mock EmailService emailService;
    @Mock jakarta.persistence.EntityManager entityManager;
    @InjectMocks UserService userService;

    private UserRow user;
    private UUID userId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        user = new UserRow();
        user.setId(userId); user.setUserNo("S001"); user.setRealName("张三");
        user.setEmail("a@b.com"); user.setRole(UserRole.STUDENT);
        user.setStatus(UserStatus.ACTIVE);
        user.setFailedLoginCount((short) 0); user.setNoShowCount((short) 0);

        lenient().when(userRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,UserRow> inserted_userRepository=new java.util.HashMap<>();
        lenient().when(userRepository.insert(any(UserRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,UserRow.class);inserted_userRepository.put(row.getId(),row);return 1;});
        lenient().when(userRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_userRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==UserRow.class).map(f->{try{f.setAccessible(true);return (UserRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(userRepository.lockById(any())).thenAnswer(inv->userRepository.findById(inv.getArgument(0)));
        lenient().when(changeRequestRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,UserChangeRequestRow> inserted_changeRequestRepository=new java.util.HashMap<>();
        lenient().when(changeRequestRepository.insert(any(UserChangeRequestRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,UserChangeRequestRow.class);inserted_changeRequestRepository.put(row.getId(),row);return 1;});
        lenient().when(changeRequestRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_changeRequestRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==UserChangeRequestRow.class).map(f->{try{f.setAccessible(true);return (UserChangeRequestRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(changeRequestRepository.lockById(any())).thenAnswer(inv->changeRequestRepository.findById(inv.getArgument(0)));
}

    @Test
    void getProfile_returnsDto() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        UserProfileResponse resp = userService.getProfile(userId);
        assertThat(resp.userNo()).isEqualTo("S001");
        assertThat(resp.email()).isEqualTo("a@b.com");
    }

    @Test
    void getProfile_notFound_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> userService.getProfile(userId))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESOURCE_NOT_FOUND);
    }

    @Test
    void updateProfile_changeEmail_success() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(userRepository.existsByEmail("new@b.com")).thenReturn(false);



        UpdateProfileRequest req = new UpdateProfileRequest(); req.setEmail("new@b.com");
        userService.updateProfile(userId, req);

        // Email change goes through verification flow: email stays unchanged, pendingEmail is set
        assertThat(user.getEmail()).isEqualTo("a@b.com");
        assertThat(user.getPendingEmail()).isEqualTo("new@b.com");
        verify(emailService).sendEmailChange(eq("new@b.com"), any(), any());
    }

    @Test
    void updateProfile_duplicateEmail_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(userRepository.existsByEmail("new@b.com")).thenReturn(true);

        UpdateProfileRequest req = new UpdateProfileRequest(); req.setEmail("new@b.com");
        assertThatThrownBy(() -> userService.updateProfile(userId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.EMAIL_DUPLICATE);
    }

    @Test
    void updateProfile_changePassword_wrongOldPassword_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(any(), any())).thenReturn(false);

        UpdateProfileRequest req = new UpdateProfileRequest();
        req.setOldPassword("wrong"); req.setNewPassword("newPass123");
        assertThatThrownBy(() -> userService.updateProfile(userId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.WRONG_CREDENTIALS);
    }

    @Test
    void createChangeRequest_success() {
        when(userRepository.lockById(userId)).thenReturn(Optional.of(user));
        when(changeRequestRepository.existsByUserIdAndFieldNameAndStatus(userId, "realName", ChangeRequestStatus.PENDING))
                .thenReturn(false);



        ChangeFieldRequest req = new ChangeFieldRequest(); req.setFieldName("realName"); req.setNewValue("李四");
        ChangeRequestResponse resp = userService.createChangeRequest(userId, req);
        assertThat(resp.fieldName()).isEqualTo("realName");
        assertThat(resp.newValue()).isEqualTo("李四");
    }

    @Test
    void createChangeRequest_pendingExists_throws() {
        when(userRepository.lockById(userId)).thenReturn(Optional.of(user));
        when(changeRequestRepository.existsByUserIdAndFieldNameAndStatus(userId, "realName", ChangeRequestStatus.PENDING))
                .thenReturn(true);

        ChangeFieldRequest req = new ChangeFieldRequest(); req.setFieldName("realName"); req.setNewValue("李四");
        assertThatThrownBy(() -> userService.createChangeRequest(userId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PARAM_INVALID)
                .hasFieldOrPropertyWithValue("reason", "CHANGE_REQUEST_ALREADY_PENDING");
    }

    @Test
    void listMyChangeRequests_returnsPage() {
        when(reads.requests(userId,1,20)).thenReturn(com.libseat.dto.PageResult.of(List.of(),0,1,20));
        var result=userService.listMyChangeRequests(userId,1,20);assertThat(result.items()).isEmpty();assertThat(result.total()).isZero();verify(reads).requests(userId,1,20);
    }
}
