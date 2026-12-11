package com.libseat.persistence.probe;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;

public interface UserProbeMapper extends BaseMapper<ProbeModels.UserRow> {
    @org.apache.ibatis.annotations.Select("select * from users where user_id=#{id} for update")
    ProbeModels.UserRow lock(java.util.UUID id);
    @org.apache.ibatis.annotations.Select("select pg_backend_pid()")
    int connectionId();

}
