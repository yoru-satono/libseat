package com.libseat.analytics.online;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Test-only one-second snapshots. Missing counters are explicit, never replaced with zero. */
final class ResourceSampler implements AutoCloseable {
    final Path out;final List<Map<String,Object>> markers=new ArrayList<>();
    void mark(String label){phase=label;markers.add(Map.of("phase",label,"at",Instant.now(),"nanoTime",System.nanoTime()));}
    final AtomicBoolean running=new AtomicBoolean(true);final Thread thread;volatile String phase="setup";
    static String file(String path){try{return Files.readString(Path.of(path));}catch(Exception e){return "UNAVAILABLE:"+e.getClass().getSimpleName();}}
    static String link(String path){try{return Files.readSymbolicLink(Path.of(path)).toString();}catch(Exception e){return "UNAVAILABLE:"+e.getClass().getSimpleName();}}
    static String command(String... args)throws Exception {var p=new ProcessBuilder(args).redirectErrorStream(true).start();String text=new String(p.getInputStream().readAllBytes());if(p.waitFor()!=0)throw new IllegalStateException("Command unavailable: "+args[0]);return text.strip();}
    ResourceSampler(OnlineFixture fixture,Path out)throws Exception {this(fixture,out,false);}
    ResourceSampler(OnlineFixture fixture,Path out,boolean writeImpactDetails)throws Exception {
        this.out=out;
        long postgres=Long.parseLong(command("docker","inspect","--format","{{.State.Pid}}",fixture.db.getContainerId()));
        var metadata=new TreeMap<String,Object>();
        metadata.put("writeImpactDetails",writeImpactDetails);
        metadata.put("limits",command("docker","inspect","--format","{\"nanoCpus\":{{.HostConfig.NanoCpus}},\"cpuQuota\":{{.HostConfig.CpuQuota}},\"cpuPeriod\":{{.HostConfig.CpuPeriod}},\"memory\":{{.HostConfig.Memory}},\"memorySwap\":{{.HostConfig.MemorySwap}},\"cpuset\":{{json .HostConfig.CpusetCpus}}}",fixture.db.getContainerId()));
        try{String root=command("docker","info","--format","{{.DockerRootDir}}");metadata.put("dockerRoot",root);metadata.put("mount",command("findmnt","-T",root,"-o","SOURCE,TARGET,FSTYPE","-n"));}catch(Exception e){metadata.put("mountUnavailable",e.getClass().getSimpleName());}
        Files.writeString(out.resolve("resource-metadata.json"),new ObjectMapper().writeValueAsString(metadata));
        long ticks=Long.parseLong(command("getconf","CLK_TCK"));
        String group=file("/proc/"+postgres+"/cgroup");String cg=group.startsWith("0::")?"/sys/fs/cgroup"+group.substring(3).strip():"/unavailable";
        thread=Thread.ofPlatform().start(()->{
            try(var connection=fixture.writer.getDataSource().getConnection();var writer=Files.newBufferedWriter(out.resolve("resources.jsonl"))){
                var jdbc=new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));var json=new ObjectMapper();
                while(running.get()){
                    long start=System.nanoTime();var row=new LinkedHashMap<String,Object>();row.put("at",Instant.now());row.put("nanoTime",start);row.put("phase",phase);row.put("jvmPid",ProcessHandle.current().pid());row.put("postgresPid",postgres);row.put("clockTicks",ticks);
                    for(String path:List.of("stat","meminfo","vmstat","diskstats","pressure/cpu","pressure/io","pressure/memory"))row.put("host/"+path,file("/proc/"+path));
                    if(writeImpactDetails){
                        long scan=System.nanoTime();var hostProcesses=new TreeMap<String,String>();var identities=new TreeMap<String,Object>();
                        try(var entries=Files.newDirectoryStream(Path.of("/proc"),p->p.getFileName().toString().matches("[0-9]+"))){for(var entry:entries){
                            String pid=entry.getFileName().toString();String stat=file(entry+"/stat");hostProcesses.put(pid,stat);
                            var identity=new TreeMap<String,String>();identity.put("executable",link(entry+"/exe"));identity.put("cgroup",file(entry+"/cgroup"));identity.put("statAfterIdentity",file(entry+"/stat"));identities.put(pid,identity);
                        }}
                        row.put("hostProcesses",hostProcesses);row.put("hostProcessIdentity",identities);row.put("hostProcessSamplerMs",(System.nanoTime()-scan)/1e6);
                        row.put("gc",java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().stream().map(g->Map.of("name",g.getName(),"count",g.getCollectionCount(),"timeMs",g.getCollectionTime())).toList());
                    }
                    var processes=new TreeMap<String,Object>();var ids=new ArrayList<Long>();ids.add(ProcessHandle.current().pid());ids.add(postgres);ProcessHandle.of(postgres).ifPresent(p->p.descendants().forEach(c->ids.add(c.pid())));
                    for(long pid:ids){var values=new TreeMap<String,String>();for(String name:List.of("stat","status","io"))values.put(name,file("/proc/"+pid+"/"+name));processes.put(Long.toString(pid),values);}row.put("processes",processes);
                    for(String name:List.of("cpu.stat","cpu.max","cpuset.cpus.effective","memory.current","memory.max","memory.events","io.stat"))row.put("cgroup/"+name,file(cg+"/"+name));
                    try{
                        long db=System.nanoTime();row.put("activity",jdbc.queryForList(writeImpactDetails?
                            "select pid,usename,backend_start,state,wait_event_type,wait_event,query_start,xact_start,cardinality(pg_blocking_pids(pid)) as blockers from pg_stat_activity where datname=current_database() and backend_type='client backend' and pid<>pg_backend_pid()":
                            "select pid,backend_start,state,wait_event_type,wait_event,query_start from pg_stat_activity where usename='online_test_reader'"));
                        row.put("database",jdbc.queryForList("select stats_reset,blks_read,blks_hit,temp_files,temp_bytes,blk_read_time,blk_write_time,deadlocks from pg_stat_database where datname=current_database()"));
                        row.put("io",jdbc.queryForList("select backend_type,object,context,reads,read_time,writes,write_time,writebacks,writeback_time,extends,extend_time,hits,evictions,fsyncs,fsync_time,stats_reset from pg_stat_io"));row.put("dbSamplerMs",(System.nanoTime()-db)/1e6);
                    }catch(Exception e){row.put("databaseUnavailable",e.getClass().getSimpleName());}
                    row.put("samplerMs",(System.nanoTime()-start)/1e6);writer.write(json.writeValueAsString(row));writer.newLine();writer.flush();
                    Thread.sleep(Math.max(1,1000-(System.nanoTime()-start)/1_000_000));
                }
            }catch(Exception e){try{Files.writeString(out.resolve("sampler-error.txt"),e.getClass().getName());}catch(Exception ignored){}}
        });
    }
    @Override public void close()throws Exception {running.set(false);thread.join(5000);if(thread.isAlive()){thread.interrupt();thread.join(2000);}Files.writeString(out.resolve("phase-markers.json"),new ObjectMapper().writeValueAsString(markers));}
}
