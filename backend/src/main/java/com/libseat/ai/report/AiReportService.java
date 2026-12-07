package com.libseat.ai.report;

import com.libseat.common.Messages;

import com.libseat.ai.*;
import com.libseat.ai.analytics.*;
import com.libseat.common.*;
import com.libseat.dto.PageResult;
import com.libseat.exception.BusinessException;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.sql.*;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class AiReportService {
    private final JdbcTemplate jdbc;
    private final AiAnalyticsAccess access;
    private final AiAnalyticsTools analytics;
    private final AiRequestLimiter limiter;
    private final AiReportWriter writer;
    private final AiProperties properties;
    private final ObjectProvider<ChatModel> models;
    private final MeterRegistry meters;
    private final Clock clock;
    private final boolean analyticsEnabled;
    private final ObjectMapper json=new ObjectMapper();
    private final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
    public AiReportService(JdbcTemplate jdbc,AiAnalyticsAccess access,AiAnalyticsTools analytics,AiRequestLimiter limiter,
            AiReportWriter writer,AiProperties properties,ObjectProvider<ChatModel> models,MeterRegistry meters,Clock clock,
            @org.springframework.beans.factory.annotation.Value("${analytics.enabled:false}") boolean analyticsEnabled){
        this.jdbc=jdbc;this.access=access;this.analytics=analytics;this.limiter=limiter;this.writer=writer;this.properties=properties;this.models=models;this.meters=meters;this.clock=clock;
        this.analyticsEnabled=analyticsEnabled;
    }
    @EventListener(ApplicationReadyEvent.class)
    public void recover(){
        try {
            for (var locale : java.util.List.of(Messages.DEFAULT_LOCALE, java.util.Locale.US)) {
                jdbc.update("""
                        update ai_reports set status='FAILED',failure_code='INTERRUPTED',failure_message=?,completed_at=CURRENT_TIMESTAMP
                        where status='GENERATING' and locale=?
                        """, Messages.text(locale, "aiReportService.interrupted"), locale.toLanguageTag());
            }
        }
        catch(org.springframework.dao.DataAccessException missingSchema){org.slf4j.LoggerFactory.getLogger(getClass()).warn("AI report storage unavailable; apply the AI5 business migration before generating reports");}
    }
    @PreDestroy public void close(){executor.shutdownNow();}
    public AiReportView.Request normalize(AiReportView.Request request){
        if(request.requestId()==null)throw invalid(Messages.text("aiReportService.message2"));
        var today=LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
        var monday=request.weekStart()==null?today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1):request.weekStart();
        if(monday.getDayOfWeek()!=DayOfWeek.MONDAY || !monday.plusDays(6).isBefore(today))throw invalid(Messages.text("aiReportService.message3"));
        String area=request.area()==null || request.area().isBlank()?null:request.area().strip();
        com.libseat.service.AnalyticsService.validate(monday,monday.plusDays(6),request.floor(),area);
        return new AiReportView.Request(request.requestId(),monday,request.libraryId(),request.floor(),area);
    }
    /** Serialized admission closes the local idempotency/permit race; the database also enforces uniqueness. */
    public synchronized AiReportView create(UUID owner,AiReportView.Request request){
        access.requireAdmin(owner);var query=normalize(request);String encoded=json.writeValueAsString(query);
        String hash=com.libseat.ai.knowledge.KnowledgeCatalog.hash(encoded);
        var old=jdbc.query("select * from ai_reports where owner_id=? and request_id=?",this::map,owner,query.requestId());
        if(!old.isEmpty()){
            if(!old.getFirst().query().equals(query))throw invalid(Messages.text("aiReportService.message4"));
            access.requireAdmin(owner);return old.getFirst();
        }
        if(!analyticsEnabled)throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.message("aiReportService.message5"));
        if(!properties.isActive() || models.getIfAvailable()==null)throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.message("aiReportService.message6"));
        var locale=Messages.currentLocale();
        final boolean modern=analytics.online();
        var permit=limiter.acquire(owner);UUID id=UUID.randomUUID();long started=System.nanoTime();
        try {
            jdbc.update("""
                    insert into ai_reports(report_id,owner_id,request_id,query,filter_hash,status,provider,model,prompt_version,template_version,created_at,locale)
                    values(?,?,?,?::jsonb,?,'GENERATING',?,?,?,?,?,?)
                    """,id,owner,query.requestId(),encoded,hash,properties.selectedProvider(),models.getObject().getOptions().getModel(),modern?AiReportWriter.PROMPT_V2:AiReportWriter.PROMPT_VERSION,modern?ReportContent.ONLINE_V2:ReportContent.VERSION,Timestamp.from(clock.instant()),locale.toLanguageTag());
            executor.submit(() -> Messages.withLocale(locale, () -> generate(owner,id,query,permit,started,modern)));
        } catch(RuntimeException failure){permit.close();fail(id,"UNAVAILABLE",Messages.text("aiReportService.message7"),started);throw failure;}
        return get(owner,id);
    }
    private void generate(UUID owner,UUID id,AiReportView.Request query,AiRequestLimiter.Permit permit,long started,boolean modern){
        String outcome="failed";
        try{
            access.requireAdmin(owner);
            var evidence=modern?analytics.reportV2(owner,query.weekStart(),query.libraryId(),query.floor(),query.area()):analytics.report(owner,query.weekStart(),query.libraryId(),query.floor(),query.area());
            if(modern)evidence.put("reportId",id.toString());
            var document=modern?ReportContent.buildV2(json.valueToTree(evidence)):ReportContent.build(json.valueToTree(evidence));
            jdbc.update("update ai_reports set document=?::jsonb where report_id=? and status='GENERATING'",json.writeValueAsString(document),id);
            access.requireAdmin(owner);
            long remaining=properties.getTimeout().toNanos()-(System.nanoTime()-started);
            if(remaining<=0)throw new TimeoutException();
            var result=writer.write(document,Duration.ofNanos(remaining));
            if(System.nanoTime()-started>properties.getTimeout().toNanos())throw new TimeoutException();
            access.requireAdmin(owner);
            ReportContent.validate(json.valueToTree(result.selection()),document);
            int updated=jdbc.update("""
                    update ai_reports set status='READY',selection=?::jsonb,model=?,input_tokens=?,output_tokens=?,usage_known=?,duration_ms=?,completed_at=?
                    where report_id=? and status='GENERATING'
                    """,json.writeValueAsString(result.selection()),result.model(),result.inputTokens(),result.outputTokens(),result.inputTokens()+result.outputTokens()>0,
                    elapsed(started),Timestamp.from(clock.instant()),id);
            if(updated==1){outcome="succeeded";meters.counter("libseat.ai.report.tokens","kind","input").increment(result.inputTokens());meters.counter("libseat.ai.report.tokens","kind","output").increment(result.outputTokens());}
        }catch(Exception failure){
            String code=failure instanceof BusinessException busy && "ANALYTICS_BUSY".equals(busy.getReason())?"BUSY":failure instanceof IllegalArgumentException?"INVALID_OUTPUT":failure instanceof BusinessException b && b.getErrorCode()!=ErrorCode.SERVICE_UNAVAILABLE?"ACCESS_OR_INPUT":
                    failure instanceof TimeoutException || failure.getCause() instanceof TimeoutException?"TIMEOUT":"UNAVAILABLE";
            fail(id,code,switch(code){case "BUSY"->Messages.text("online.error.ANALYTICS_BUSY");case "INVALID_OUTPUT"->Messages.text("aiReportService.message8");case "ACCESS_OR_INPUT"->Messages.text("aiReportService.message9");case "TIMEOUT"->Messages.text("aiReportService.message10");default->Messages.text("aiReportService.message11");},started);
        }finally{
            permit.close();
            meters.counter("libseat.ai.report.requests","outcome",outcome).increment();
            meters.timer("libseat.ai.report.duration","outcome",outcome).record(elapsed(started),TimeUnit.MILLISECONDS);
            org.slf4j.LoggerFactory.getLogger(getClass()).info("AI report={} outcome={} durationMs={}",id,outcome,elapsed(started));
        }
    }
    private void fail(UUID id,String code,String message,long started){jdbc.update("update ai_reports set status='FAILED',failure_code=?,failure_message=?,duration_ms=?,completed_at=? where report_id=? and status='GENERATING'",code,message,elapsed(started),Timestamp.from(clock.instant()),id);}
    public AiReportView get(UUID owner,UUID id){access.requireAdmin(owner);var rows=jdbc.query("select * from ai_reports where report_id=? and owner_id=?",this::map,id,owner);if(rows.isEmpty())throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);access.requireAdmin(owner);return rows.getFirst();}
    public PageResult<AiReportView> list(UUID owner,int page,int pageSize){
        access.requireAdmin(owner);if(page<1 || page>10000 || pageSize<1 || pageSize>50)throw invalid(Messages.text("aiReportService.message12"));
        // Large snapshots are not loaded or serialized in the list response.
        var items=jdbc.query("select report_id,query,status,provider,model,prompt_version,template_version,input_tokens,output_tokens,usage_known,duration_ms,failure_code,failure_message,created_at,completed_at,locale,null::jsonb as document,null::jsonb as selection from ai_reports where owner_id=? order by created_at desc,report_id limit ? offset ?",this::map,owner,pageSize,(page-1L)*pageSize);
        long total=jdbc.queryForObject("select count(*) from ai_reports where owner_id=?",Long.class,owner);access.requireAdmin(owner);return PageResult.of(items,total,page,pageSize);
    }
    public void delete(UUID owner,UUID id){var report=get(owner,id);if(report.status().equals("GENERATING"))throw invalid(Messages.text("aiReportService.message13"));access.requireAdmin(owner);jdbc.update("delete from ai_reports where report_id=? and owner_id=? and status<>'GENERATING'",id,owner);}
    private AiReportView map(ResultSet r,int row)throws SQLException{
        var document=r.getString("document")==null?null:json.readValue(r.getString("document"),ReportContent.Document.class);
        var selection=r.getString("selection")==null?null:json.readValue(r.getString("selection"),ReportContent.Selection.class);
        String locale = r.getString("locale");
        return new AiReportView(r.getObject("report_id",UUID.class),json.readValue(r.getString("query"),AiReportView.Request.class),r.getString("status"),document,selection,r.getString("provider"),r.getString("model"),r.getString("prompt_version"),r.getString("template_version"),r.getInt("input_tokens"),r.getInt("output_tokens"),r.getBoolean("usage_known"),r.getLong("duration_ms"),r.getString("failure_code"),r.getString("failure_message"),r.getTimestamp("created_at").toInstant(),r.getTimestamp("completed_at")==null?null:r.getTimestamp("completed_at").toInstant(),
                document==null || selection==null?List.of():ReportContent.statements(document,selection.summaryFactIds()),document==null || selection==null?List.of():ReportContent.statements(document,selection.changeFactIds()),selection==null?List.of():Messages.withLocale(Messages.language(locale), () -> ReportContent.suggestions(selection)),locale);
    }
    private static long elapsed(long started){return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);}
    private static BusinessException invalid(String message){return new BusinessException(ErrorCode.PARAM_INVALID,message);}
}
