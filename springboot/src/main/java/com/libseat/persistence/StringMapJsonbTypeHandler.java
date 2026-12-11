package com.libseat.persistence;

import java.util.Map;
import tools.jackson.core.type.TypeReference;

public final class StringMapJsonbTypeHandler extends JsonbTypeHandler<Map<String, String>> {
    public StringMapJsonbTypeHandler() { super(new TypeReference<>() {}); }
}
