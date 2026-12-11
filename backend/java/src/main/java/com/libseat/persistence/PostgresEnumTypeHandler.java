package com.libseat.persistence;

import java.sql.*;
import java.util.Objects;
import org.apache.ibatis.type.*;

/** Unspecified PostgreSQL parameter type supports both native ENUM and textual columns. */
public final class PostgresEnumTypeHandler<E extends Enum<E>> extends BaseTypeHandler<E> {
    private final Class<E> type;
    public PostgresEnumTypeHandler(Class<E> type) { this.type = Objects.requireNonNull(type); }
    @Override public void setNonNullParameter(PreparedStatement ps, int i, E value, JdbcType jdbcType) throws SQLException { ps.setObject(i, value.name(), Types.OTHER); }
    private E value(String name) { return name == null ? null : Enum.valueOf(type, name); }
    @Override public E getNullableResult(ResultSet rs, String name) throws SQLException { return value(rs.getString(name)); }
    @Override public E getNullableResult(ResultSet rs, int i) throws SQLException { return value(rs.getString(i)); }
    @Override public E getNullableResult(CallableStatement cs, int i) throws SQLException { return value(cs.getString(i)); }
}
