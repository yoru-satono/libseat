package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

@TableName(value="email_tokens", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class EmailTokenRow {
    @TableId(value="token_id", type=IdType.INPUT) private UUID id = UUID.randomUUID();
    private UUID userId;
    private String token;
    private TokenType type;
    private OffsetDateTime expiresAt;
    private String targetEmail;
    private OffsetDateTime usedAt;
    @TableField(value="created_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
}
