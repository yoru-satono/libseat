package com.libseat.persistence;

import java.util.Map;
import tools.jackson.core.type.TypeReference;

public final class ObjectMapJsonbTypeHandler extends JsonbTypeHandler<Map<String, Object>> {
    public ObjectMapJsonbTypeHandler() { super(new TypeReference<>() {}); }
}
