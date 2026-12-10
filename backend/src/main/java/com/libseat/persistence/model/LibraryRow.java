package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

@TableName(value="libraries", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class LibraryRow {
    @TableId(value="library_id", type=IdType.INPUT) private UUID id = UUID.randomUUID();
    private String name;
    private String address;
    private String logoUrl;
    @TableField(value="created_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
}
