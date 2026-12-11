package com.libseat.ai;

import com.libseat.exception.BusinessException;
import com.libseat.common.Messages;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class AiRequestLimiterTest {
    @Test void sameOwnerAndGlobalCapacityAreDistinguishedWithoutReleasingAnExistingPermit(){
        var config=new AiProperties();var limiter=new AiRequestLimiter(config);var owner=UUID.randomUUID();
        var permits=new ArrayList<AiRequestLimiter.Permit>();permits.add(limiter.acquire(owner));
        for(int i=1;i<config.getMaxConcurrent();i++)permits.add(limiter.acquire(UUID.randomUUID()));
        for(var locale:List.of(Locale.SIMPLIFIED_CHINESE,Locale.US))Messages.withLocale(locale,()->{
            assertThatThrownBy(()->limiter.acquire(owner)).isInstanceOfSatisfying(BusinessException.class,e->{assertThat(e.getReason()).isEqualTo("AI_OWNER_BUSY");assertThat(e.getErrorCode().getCode()).isEqualTo("C0002");assertThat(e.getMessage()).isEqualTo(Messages.text("aiRequestLimiter.message"));});
            assertThatThrownBy(()->limiter.acquire(UUID.randomUUID())).isInstanceOfSatisfying(BusinessException.class,e->{assertThat(e.getReason()).isEqualTo("AI_CONCURRENCY_LIMIT");assertThat(e.getErrorCode().getCode()).isEqualTo("C0002");});
            return null;
        });
        permits.getFirst().close();permits.getFirst().close();
        try(var replacement=limiter.acquire(owner)){
            assertThatThrownBy(()->limiter.acquire(UUID.randomUUID())).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo("AI_CONCURRENCY_LIMIT"));
        }
        permits.forEach(AiRequestLimiter.Permit::close);
    }
}
