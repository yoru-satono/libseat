package com.libseat.analytics.online;

import io.micrometer.core.instrument.MeterRegistry;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.LoggerFactory;

/** Internal diagnostics. Never retains SQL, parameters, exception messages or user identities. */
final class OnlineAnalyticsDiagnostics {
    enum Stage { ACQUIRE, HOLD, SQL, REQUEST, ADMISSION }
    record Frame(String type,String method,int line) {}
    record Cause(String type,String sqlState,Integer vendorCode,List<Frame> frames) {}
    record Timing(long count,double totalMs) {}
    record Failure(UUID id,Instant at,String operation,String stage,String reason,double elapsedMs,
                   Map<String,Timing> timings,List<Cause> causes) {}
    private static final ThreadLocal<Scope> CURRENT=new ThreadLocal<>();
    private final MeterRegistry meters;
    private final Consumer<Failure> sink;
    OnlineAnalyticsDiagnostics(MeterRegistry meters,Consumer<Failure> sink){this.meters=meters;this.sink=sink;}
    static Scope current(){return CURRENT.get();}
    Scope begin(String operation){var scope=new Scope(operation,CURRENT.get());CURRENT.set(scope);return scope;}
    static List<Throwable> chain(Throwable error){
        var result=new ArrayList<Throwable>();var seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        var queue=new ArrayDeque<Throwable>();queue.add(error);
        while(!queue.isEmpty() && result.size()<32){var e=queue.removeFirst();if(!seen.add(e))continue;result.add(e);
            if(e.getCause()!=null)queue.add(e.getCause());
            if(e instanceof org.springframework.transaction.TransactionSystemException tx && tx.getApplicationException()!=null)queue.add(tx.getApplicationException());
            if(e instanceof SQLException sql && sql.getNextException()!=null)queue.add(sql.getNextException());}
        return result;
    }
    static String reason(Throwable error,Scope scope){
        var chain=chain(error);
        for(var e:chain)if(e instanceof org.springframework.transaction.TransactionTimedOutException || e instanceof SQLException sql && "57014".equals(sql.getSQLState()))return "ANALYTICS_TIMEOUT";
        // Hikari 7 emits this exact exception on pool wait expiry, with its last connection failure as cause/next.
        // Any underlying failure or unknown state stays UNAVAILABLE, even if the pool happens to be full.
        var e=scope.acquireFailure;
        if(scope.hikariAcquire && e!=null && chain.stream().anyMatch(c->c==e) && e.getClass()==SQLTransientConnectionException.class){
            var sql=(SQLException)e;
            if(sql.getCause()==null && sql.getNextException()==null && sql.getSQLState()==null && sql.getErrorCode()==0)return "ANALYTICS_BUSY";
        }
        return "ANALYTICS_UNAVAILABLE";
    }
    final class Scope implements AutoCloseable {
        final String operation;final Scope parent;final long started=System.nanoTime();
        final EnumMap<Stage,long[]> timings=new EnumMap<>(Stage.class);
        Stage failedStage;Throwable acquireFailure;boolean hikariAcquire;boolean closed;
        Scope(String operation,Scope parent){this.operation=operation;this.parent=parent;}
        void record(Stage stage,long started,Throwable error){
            long nanos=System.nanoTime()-started;var total=timings.computeIfAbsent(stage,k->new long[2]);total[0]++;total[1]+=nanos;
            meters.timer("libseat.analytics.stage.duration","operation",operation,"stage",stage.name().toLowerCase(Locale.ROOT),"outcome",error==null?"success":"failure").record(nanos,TimeUnit.NANOSECONDS);
            if(error!=null && failedStage==null)failedStage=stage;
        }
        Failure failure(String reason,Throwable error){
            var times=new TreeMap<String,Timing>();timings.forEach((k,v)->times.put(k.name().toLowerCase(Locale.ROOT),new Timing(v[0],v[1]/1e6)));
            var causes=new ArrayList<Cause>();
            if(error!=null)for(var e:chain(error)){
                var frames=Arrays.stream(e.getStackTrace()).limit(8).map(f->new Frame(f.getClassName(),f.getMethodName(),f.getLineNumber())).toList();
                String state=e instanceof SQLException sql?sql.getSQLState():null;
                if(state!=null && !state.matches("[0-9A-Z]{5}"))state=null;
                causes.add(new Cause(e.getClass().getName(),state,e instanceof SQLException sql?sql.getErrorCode():null,frames));
            }
            var failure=new Failure(UUID.randomUUID(),Instant.now(),operation,(failedStage==null?Stage.REQUEST:failedStage).name().toLowerCase(Locale.ROOT),reason,(System.nanoTime()-started)/1e6,Map.copyOf(times),List.copyOf(causes));
            LoggerFactory.getLogger(OnlineAnalyticsDiagnostics.class).warn("Online analytics diagnostic {}",failure);
            // An optional internal observer must never change the request's result.
            try{sink.accept(failure);}catch(RuntimeException ignored){LoggerFactory.getLogger(OnlineAnalyticsDiagnostics.class).warn("Online analytics diagnostic observer failed");}
            return failure;
        }
        @Override public void close(){if(!closed){closed=true;if(parent==null)CURRENT.remove();else CURRENT.set(parent);}}
    }
}
