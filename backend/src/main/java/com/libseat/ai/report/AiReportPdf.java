package com.libseat.ai.report;

import java.io.*;
import java.awt.Color;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Embedded-font, vector A4 report; no browser, network, warehouse or model call. */
@Component
public class AiReportPdf {
    public byte[] render(AiReportView report) {
        if(!report.status().equals("READY") || !ReportContent.VERSION.equals(report.templateVersion()))
            throw new com.libseat.exception.BusinessException(com.libseat.common.ErrorCode.PARAM_INVALID,"仅支持下载已完成的当前版本周报");
        try(var doc=new PDDocument();var fontStream=getClass().getResourceAsStream("/fonts/LibSeatReportSC-Regular.ttf")) {
            if(fontStream==null)throw new IOException("Missing report font");
            var font=PDType0Font.load(doc,fontStream,true);var layout=new Layout(doc,font);
            var d=report.document();var e=d.evidence();
            layout.title("LibSeat 运营周报");
            layout.text(e.path("current").path("dateFrom").asString()+" - "+e.path("current").path("dateTo").asString(),15,Color.DARK_GRAY);
            layout.text(scope(e.path("filter")),11,Color.DARK_GRAY);
            layout.text("生成于 "+DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai")).format(report.completedAt())+"（上海时间）",9,Color.GRAY);
            layout.heading("01  范围与发布状态");
            layout.text(ReportContent.coverage("本期",e.path("current")));layout.text(ReportContent.coverage("前期",e.path("previous")));
            if(!e.path("comparable").asBoolean())layout.text("数据不完整：仅展示已发布汇总，不计算差值或排名。",11,new Color(153,91,13));
            layout.text("质量：本期 "+quality(e.path("current"))+" / 前期 "+quality(e.path("previous")));
            for(var line:report.summary())layout.text(line);
            layout.heading("02  核心指标");
            for(var row:d.metrics()){
                layout.text(row.label()+"    本期 "+row.current()+"    前期 "+row.previous(),11,new Color(22,61,70));
                if(!row.numeratorDenominator().isEmpty())layout.text("分子/分母：本期 "+row.numeratorDenominator()+"；前期 "+row.previousNumeratorDenominator(),9,Color.GRAY);
            }
            layout.heading("03  周期比较");
            for(var row:d.metrics())layout.text(row.label()+"："+row.change());
            for(var trend:d.trends())layout.chart(trend);
            layout.heading("04  主要变化");
            if(report.highlights().isEmpty())layout.text(e.path("comparable").asBoolean()?"本轮未选取额外变化重点，完整差值见周期比较。":"两周数据未完整发布，暂停变化结论。");
            for(var line:report.highlights())layout.text(line);
            layout.heading("05  待验证建议");for(var line:report.suggestions())layout.text(line);
            layout.heading("06  数据来源与复核");
            layout.text("本报告来自离线分析快照。比例按分子分母汇总；系统记录使用分钟数不是物理占座，候补转化不是通知点击率。");
            layout.text("报告 "+report.id(),9,Color.GRAY);
            layout.text("模型 "+report.provider()+" / "+report.model()+"；提示词 "+report.promptVersion()+"；模板 "+report.templateVersion(),9,Color.GRAY);
            layout.text("输入/输出 Token："+report.inputTokens()+" / "+report.outputTokens()+"；用量"+(report.usageKnown()?"已知":"未知")+"；生成耗时 "+report.durationMs()+"ms",9,Color.GRAY);
            for(String period:List.of("current","previous")){
                layout.ensure(95);
                layout.text(period.equals("current")?"本期发布证据":"前期发布证据",12,new Color(22,61,70));
                var p=e.path(period);
                layout.text("统计截点："+nullable(p.path("asOfFrom"))+" 至 "+nullable(p.path("asOfTo")),9,Color.GRAY);
                for(var batch:p.path("partitions")){
                    layout.ensure(44);
                    layout.text(batch.path("businessDate").asString()+" | "+batch.path("quality").asString()+" | 截点 "+batch.path("asOf").asString()+" | 发布于 "+batch.path("generatedAt").asString(),8,Color.DARK_GRAY);
                    layout.text("模型批次 "+batch.path("modelRunId").asString()+"；输入批次 "+batch.path("inputRunId").asString(),8,Color.GRAY);
                }
            }
            layout.close();
            for(int i=0;i<doc.getNumberOfPages();i++)try(var stream=new PDPageContentStream(doc,doc.getPage(i),PDPageContentStream.AppendMode.APPEND,true)){
                stream.beginText();stream.setFont(font,8);stream.setNonStrokingColor(Color.GRAY);stream.newLineAtOffset(46,27);stream.showText("LIBSEAT / WEEKLY    "+(i+1)+" / "+doc.getNumberOfPages());stream.endText();
            }
            doc.getDocumentInformation().setTitle("LibSeat 运营周报");var bytes=new ByteArrayOutputStream();doc.save(bytes);return bytes.toByteArray();
        }catch(IOException failure){throw new IllegalStateException("PDF export unavailable",failure);}
    }
    public static String scope(JsonNode filter){return filter.path("libraryName").asString()+ (filter.path("floor").isNull()?"":" · "+filter.path("floor").asString()+"楼")+(filter.path("area").isNull()?"":" · "+switch(filter.path("area").asString()){case "QUIET"->"安静区";case "DISCUSSION"->"讨论区";case "COMPUTER"->"电脑区";default->"";});}
    private static String quality(JsonNode p){return p.path("quality").isNull()?"未发布":p.path("quality").asString();}
    private static String nullable(JsonNode n){return n.isNull()?"暂无":n.asString();}
    private static final class Layout implements AutoCloseable {
        final PDDocument doc;final PDType0Font font;PDPageContentStream stream;float y;
        final float width=503;final Color ink=new Color(27,48,55);
        Layout(PDDocument doc,PDType0Font font)throws IOException{this.doc=doc;this.font=font;page();}
        void page()throws IOException{if(stream!=null)stream.close();var p=new PDPage(PDRectangle.A4);doc.addPage(p);stream=new PDPageContentStream(doc,p);y=792;}
        void ensure(float height)throws IOException{if(y-height<52)page();}
        void title(String s)throws IOException{text(s,25,ink);y-=8;}
        void heading(String s)throws IOException{ensure(65);y-=16;stream.setStrokingColor(new Color(205,218,220));stream.moveTo(46,y);stream.lineTo(549,y);stream.stroke();y-=22;text(s,14,ink);y-=2;}
        void text(String s)throws IOException{text(s,10,ink);}
        void text(String source,float size,Color color)throws IOException{
            var line=new StringBuilder();float length=0;
            for(int cp:source.codePoints().toArray()){
                String character=new String(Character.toChars(cp));
                if(cp=='\n'){draw(line.toString(),size,color);line.setLength(0);length=0;continue;}
                if(Character.isISOControl(cp))continue;
                try{font.encode(character);}catch(IllegalArgumentException missing){character="?";}
                float w=font.getStringWidth(character)*size/1000;
                if(length+w>width){draw(line.toString(),size,color);line.setLength(0);length=0;}
                line.append(character);length+=w;
            }
            if(!line.isEmpty())draw(line.toString(),size,color);y-=4;
        }
        void draw(String text,float size,Color color)throws IOException{ensure(size+5);stream.beginText();stream.setFont(font,size);stream.setNonStrokingColor(color);stream.newLineAtOffset(46,y);stream.showText(text);stream.endText();y-=size+5;}
        void chart(ReportContent.Trend trend)throws IOException{
            ensure(212);y-=12;text(trend.title()+"（"+trend.unit()+"）",12,ink);
            float top=y-8,left=76,bottom=top-112,chartWidth=449;
            double max=java.util.stream.Stream.concat(trend.current().stream(),trend.previous().stream()).map(ReportContent.Point::value).filter(Objects::nonNull).mapToDouble(Double::doubleValue).max().orElse(1);max=Math.max(max,1);
            stream.setStrokingColor(new Color(221,229,230));stream.setLineWidth(.6f);
            for(int i=0;i<=2;i++){float yy=bottom+i*56;stream.moveTo(left,yy);stream.lineTo(left+chartWidth,yy);stream.stroke();label(String.format(Locale.ROOT,"%.1f",max*i/2),46,yy,8,Color.GRAY);}
            for(int series=0;series<2;series++){
                var points=series==0?trend.current():trend.previous();var color=series==0?new Color(16,108,125):new Color(121,134,144);stream.setStrokingColor(color);stream.setLineWidth(1.7f);stream.setLineDashPattern(series==0?new float[]{}:new float[]{4,3},0);boolean connected=false;
                for(int i=0;i<points.size();i++){var point=points.get(i);if(point.value()==null){if(connected)stream.stroke();connected=false;continue;}float x=left+i*chartWidth/6,yy=bottom+(float)(point.value()/max*112);if(connected)stream.lineTo(x,yy);else stream.moveTo(x,yy);connected=true;}
                if(connected)stream.stroke();
            }
            stream.setLineDashPattern(new float[]{},0);
            for(int i=0;i<7;i++)label("周"+"一二三四五六日".charAt(i),left+i*chartWidth/6-8,bottom-16,8,Color.GRAY);
            label("实线：本期 / 虚线：前期；缺失或空分母处断线",left,bottom-35,8,Color.GRAY);y=bottom-50;
        }
        void label(String text,float x,float yy,float size,Color color)throws IOException{stream.beginText();stream.setFont(font,size);stream.setNonStrokingColor(color);stream.newLineAtOffset(x,yy);stream.showText(text);stream.endText();}
        @Override public void close()throws IOException{stream.close();}
    }
}
