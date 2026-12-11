package com.libseat.persistence;

import java.sql.*;
import java.util.UUID;
import org.apache.ibatis.type.*;

public final class UuidTypeHandler extends BaseTypeHandler<UUID> {
    @Override public void setNonNullParameter(PreparedStatement ps, int i, UUID value, JdbcType type) throws SQLException { ps.setObject(i, value); }
    @Override public UUID getNullableResult(ResultSet rs, String name) throws SQLException { return rs.getObject(name, UUID.class); }
    @Override public UUID getNullableResult(ResultSet rs, int i) throws SQLException { return rs.getObject(i, UUID.class); }
    @Override public UUID getNullableResult(CallableStatement cs, int i) throws SQLException { return cs.getObject(i, UUID.class); }
}
