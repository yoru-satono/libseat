package com.libseat.persistence;

import java.sql.*;
import org.apache.ibatis.type.*;
import org.postgresql.util.PGobject;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Subclasses retain Map value types; do not globally register this handler for Map. */
public abstract class JsonbTypeHandler<T> extends BaseTypeHandler<T> {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final TypeReference<T> type;
    protected JsonbTypeHandler(TypeReference<T> type) { this.type = type; }
    @Override public void setNonNullParameter(PreparedStatement ps, int i, T value, JdbcType jdbcType) throws SQLException {
        try {
            var json = new PGobject(); json.setType("jsonb"); json.setValue(JSON.writeValueAsString(value)); ps.setObject(i, json);
        } catch (RuntimeException e) { throw new SQLException("Cannot encode JSONB", e); }
    }
    private T read(String text) throws SQLException {
        if (text == null) return null;
        try { return JSON.readValue(text, type); }
        catch (RuntimeException e) { throw new SQLException("Cannot decode JSONB", e); }
    }
    @Override public T getNullableResult(ResultSet rs, String name) throws SQLException { return read(rs.getString(name)); }
    @Override public T getNullableResult(ResultSet rs, int i) throws SQLException { return read(rs.getString(i)); }
    @Override public T getNullableResult(CallableStatement cs, int i) throws SQLException { return read(cs.getString(i)); }
}
