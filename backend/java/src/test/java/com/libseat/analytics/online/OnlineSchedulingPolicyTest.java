package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class OnlineSchedulingPolicyTest {
    @Test void timeoutRemovesTheWaitingTicketAndBothConnectionLeasesCanBeReturned()throws Exception {
        var one=org.mockito.Mockito.mock(java.sql.Connection.class);var two=org.mockito.Mockito.mock(java.sql.Connection.class);
        var dispatcher=new OnlineSchedulingScreenTest.Dispatcher(true,one,two);
        var first=dispatcher.acquire(false);var second=dispatcher.acquire(false);
        try{assertThatThrownBy(()->dispatcher.acquire(true)).isInstanceOf(OnlineSchedulingScreenTest.Busy.class);assertThat(dispatcher.pending).isEmpty();assertThat(dispatcher.free).isEmpty();}
        finally{dispatcher.release(first.connection());dispatcher.release(second.connection());}
        assertThat(dispatcher.free).hasSize(2);assertThat(dispatcher.peakRunning).isEqualTo(2);
    }
    @Test void fifoAndShortFirstUseTheSameRequestsAndAgingProtectsOldLongQueries(){
        var longQuery=new OnlineSchedulingScreenTest.Ticket(false,0);var shortQuery=new OnlineSchedulingScreenTest.Ticket(true,100);
        var requests=List.of(longQuery,shortQuery);
        assertThat(OnlineSchedulingScreenTest.choose(requests,false,200)).isSameAs(longQuery);
        assertThat(OnlineSchedulingScreenTest.choose(requests,true,200)).isSameAs(shortQuery);
        assertThat(OnlineSchedulingScreenTest.choose(requests,true,OnlineSchedulingScreenTest.AGING)).isSameAs(longQuery);
        assertThat(OnlineSchedulingScreenTest.choose(List.of(),true,0)).isNull();
    }
}
