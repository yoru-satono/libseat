package com.libseat.persistence.query;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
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
import java.util.stream.Collectors;

final class QuerySupport {
    private QuerySupport() {}
    static <T> Page<T> page(int number,int size) { Pages.validate(number,size); return new Page<>(number,size); }
    static <T,R> PageResult<R> result(Page<T> page,List<R> items,int number,int size) { return PageResult.of(items,page.getTotal(),number,size); }
    static <T,K> Map<K,T> index(Collection<T> rows,Function<T,K> key) { return rows.stream().collect(Collectors.toMap(key,Function.identity())); }
    static <T,K> Set<K> ids(Collection<T> rows,Function<T,K> key) { return rows.stream().map(key).filter(Objects::nonNull).collect(Collectors.toSet()); }
    static <T> List<T> batch(Collection<? extends java.io.Serializable> ids,Function<Collection<? extends java.io.Serializable>,List<T>> load) { return ids.isEmpty()?List.of():load.apply(ids); }
}
