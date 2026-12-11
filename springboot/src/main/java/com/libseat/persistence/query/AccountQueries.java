package com.libseat.persistence.query;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.model.*;
import com.libseat.common.*;
import com.libseat.entity.*;
import com.libseat.dto.*;
import com.libseat.dto.admin.*;
import com.libseat.dto.reservation.*;
import com.libseat.dto.seat.*;
import com.libseat.dto.library.*;
import com.libseat.dto.user.*;
import com.libseat.dto.waitlist.*;
import com.libseat.dto.notification.*;
import java.time.*;
import java.util.*;
import java.util.function.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component @RequiredArgsConstructor
public class AccountQueries {
    private final UserMapper users;
    private final UserChangeRequestMapper requests;
    public PageResult<AdminUserResponse> users(UserRole role,UserStatus status,String keyword,int number,int size) {
        var page=QuerySupport.<UserRow>page(number,size);
        var query=Wrappers.<UserRow>lambdaQuery().eq(role!=null,UserRow::getRole,role).eq(status!=null,UserRow::getStatus,status);
        if(keyword!=null && !keyword.isBlank()) {var pattern="%"+keyword.trim().toLowerCase(Locale.ROOT)+"%";query.apply("(lower(user_no) like {0} or lower(real_name) like {0})",pattern);}
        users.selectPage(page,query.orderByDesc(UserRow::getCreatedAt));
        return QuerySupport.result(page,page.getRecords().stream().map(u->new AdminUserResponse(u.getId(),u.getUserNo(),u.getRealName(),u.getEmail(),u.getPhone(),u.getDepartment(),u.getRole(),u.getStatus(),u.getFailedLoginCount(),u.getNoShowCount(),u.getLockedUntil(),u.getSuspendedUntil(),u.getLastLoginAt(),u.getCreatedAt(),u.getEmailVerifiedAt())).toList(),number,size);
    }
    public PageResult<ChangeRequestResponse> requests(UUID owner,int number,int size) {
        var page=QuerySupport.<UserChangeRequestRow>page(number,size);
        requests.selectPage(page,Wrappers.<UserChangeRequestRow>lambdaQuery().eq(UserChangeRequestRow::getUserId,owner).orderByDesc(UserChangeRequestRow::getCreatedAt));
        return QuerySupport.result(page,page.getRecords().stream().map(r->new ChangeRequestResponse(r.getId(),r.getFieldName(),r.getOldValue(),r.getNewValue(),r.getStatus(),r.getHandleNote(),r.getCreatedAt(),r.getHandledAt())).toList(),number,size);
    }
    public PageResult<AdminChangeRequestResponse> pending(int number,int size) {
        var page=QuerySupport.<UserChangeRequestRow>page(number,size);requests.selectPage(page,Wrappers.<UserChangeRequestRow>lambdaQuery().eq(UserChangeRequestRow::getStatus,ChangeRequestStatus.PENDING).orderByDesc(UserChangeRequestRow::getCreatedAt));
        var owners=QuerySupport.index(QuerySupport.batch(QuerySupport.ids(page.getRecords(),UserChangeRequestRow::getUserId),users::selectByIds),UserRow::getId);
        return QuerySupport.result(page,page.getRecords().stream().map(r->{var u=owners.get(r.getUserId());return new AdminChangeRequestResponse(r.getId(),u.getId(),u.getUserNo(),u.getRealName(),r.getFieldName(),r.getOldValue(),r.getNewValue(),r.getStatus(),r.getHandleNote(),r.getCreatedAt(),r.getHandledAt());}).toList(),number,size);
    }
}
