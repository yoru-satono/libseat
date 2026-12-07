package com.libseat.ai.report;

import com.libseat.common.Messages;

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
        if(!report.status().equals("READY") || !Set.of(ReportContent.VERSION,ReportContent.ONLINE_VERSION,ReportContent.ONLINE_V2).contains(report.templateVersion()))
            throw new com.libseat.exception.BusinessException(com.libseat.common.ErrorCode.PARAM_INVALID,Messages.text("aiReportPdf.message"));
        return Messages.withLocale(Messages.language(report.locale()), () -> renderSnapshot(report));
    }

    private byte[] renderSnapshot(AiReportView report) {
        try(var doc=new PDDocument();var fontStream=getClass().getResourceAsStream("/fonts/LibSeatReportSC-Regular.ttf")) {
            if(fontStream==null)throw new IOException("Missing report font");
            var font=PDType0Font.load(doc,fontStream,true);var layout=new Layout(doc,font);
            var d=report.document();var e=d.evidence();
            if((ReportContent.ONLINE_VERSION.equals(report.templateVersion()) || ReportContent.ONLINE_V2.equals(report.templateVersion())) && !e.path("metadata").path("contractVersion").asString().equals("online-v1"))throw new IllegalArgumentException("Unsupported report evidence");
            layout.title(Messages.text("aiReportPdf.message2"));
            layout.text(e.path("current").path("dateFrom").asString()+" - "+e.path("current").path("dateTo").asString(),15,Color.DARK_GRAY);
            layout.text(scope(e.path("filter")),11,Color.DARK_GRAY);
            layout.text(Messages.text("aiReportPdf.text")+DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai")).format(report.completedAt())+Messages.text("aiReportPdf.message3"),9,Color.GRAY);
            layout.heading(Messages.text("aiReportPdf.message4"));
            layout.text(ReportContent.coverage(Messages.text("aiReportPdf.message5"),e.path("current")));layout.text(ReportContent.coverage(Messages.text("aiReportPdf.message6"),e.path("previous")));
            if(!e.path("comparable").asBoolean())layout.text(Messages.text("aiReportPdf.text2"),11,new Color(153,91,13));
            layout.text(Messages.text("aiReportPdf.text3")+quality(e.path("current"))+Messages.text("aiReportPdf.message7")+quality(e.path("previous")));
            for(var line:report.summary())layout.text(line);
            layout.heading(Messages.text("aiReportPdf.message8"));
            for(var row:d.metrics()){
                layout.text(row.label()+Messages.text("aiReportPdf.message9")+row.current()+Messages.text("aiReportPdf.message10")+row.previous(),11,new Color(22,61,70));
                if(!row.numeratorDenominator().isEmpty())layout.text(Messages.text("aiReportPdf.text4")+row.numeratorDenominator()+Messages.text("aiReportPdf.message11")+row.previousNumeratorDenominator(),9,Color.GRAY);
            }
            layout.heading(Messages.text("aiReportPdf.message12"));
            for(var row:d.metrics())layout.text(row.label()+Messages.text("punctuation.colon")+row.change());
            for(var trend:d.trends())layout.chart(trend);
            layout.heading(Messages.text("aiReportPdf.message13"));
            if(report.highlights().isEmpty())layout.text(e.path("comparable").asBoolean()?Messages.text("aiReportPdf.message14"):Messages.text("aiReportPdf.message15"));
            for(var line:report.highlights())layout.text(line);
            if(ReportContent.ONLINE_V2.equals(report.templateVersion())) {
                layout.heading(Messages.text("trend.title"));
                for(var fact:d.facts())if(fact.id().startsWith("T_") || fact.id().startsWith("D_T_"))layout.text("["+fact.id()+"] "+fact.text());
                layout.heading(Messages.text("online.processTitle"));
                for(var fact:d.facts())if(fact.id().startsWith("P_"))layout.text("["+fact.id()+"] "+fact.text());
            }
            layout.heading(Messages.text("aiReportPdf.message16"));for(var line:report.suggestions())layout.text(line);
            layout.heading(Messages.text("aiReportPdf.message17"));
            layout.text(Messages.text(ReportContent.ONLINE_V2.equals(report.templateVersion())?"online.factNote":"aiReportPdf.text5"));
            layout.text(Messages.text("aiReportPdf.text6")+report.id(),9,Color.GRAY);
            layout.text(Messages.text("aiReportPdf.text7")+report.provider()+" / "+report.model()+Messages.text("aiReportPdf.message18")+report.promptVersion()+Messages.text("aiReportPdf.message19")+report.templateVersion(),9,Color.GRAY);
            layout.text(Messages.text("aiReportPdf.text8")+report.inputTokens()+" / "+report.outputTokens()+Messages.text("aiReportPdf.message20")+(report.usageKnown()?Messages.text("aiReportPdf.message21"):Messages.text("aiReportPdf.message22"))+Messages.text("aiReportPdf.message23")+report.durationMs()+"ms",9,Color.GRAY);
            if(e.has("metadata")) {layout.text(Messages.text("online.source"));layout.text(Messages.text("online.cutoff")+e.path("metadata").path("asOf").asString());}
            else for(String period:List.of("current","previous")){
                layout.ensure(95);
                layout.text(period.equals("current")?Messages.text("aiReportPdf.message24"):Messages.text("aiReportPdf.message25"),12,new Color(22,61,70));
                var p=e.path(period);
                layout.text(Messages.text("aiReportPdf.text9")+nullable(p.path("asOfFrom"))+Messages.text("aiReportPdf.message26")+nullable(p.path("asOfTo")),9,Color.GRAY);
                for(var batch:p.path("partitions")){
                    layout.ensure(44);
                    layout.text(batch.path("businessDate").asString()+" | "+batch.path("quality").asString()+Messages.text("aiReportPdf.message27")+batch.path("asOf").asString()+Messages.text("aiReportPdf.message28")+batch.path("generatedAt").asString(),8,Color.DARK_GRAY);
                    layout.text(Messages.text("aiReportPdf.text10")+batch.path("modelRunId").asString()+Messages.text("aiReportPdf.message29")+batch.path("inputRunId").asString(),8,Color.GRAY);
                }
            }
            layout.close();
            for(int i=0;i<doc.getNumberOfPages();i++)try(var stream=new PDPageContentStream(doc,doc.getPage(i),PDPageContentStream.AppendMode.APPEND,true)){
                stream.beginText();stream.setFont(font,8);stream.setNonStrokingColor(Color.GRAY);stream.newLineAtOffset(46,27);stream.showText("LIBSEAT / WEEKLY    "+(i+1)+" / "+doc.getNumberOfPages());stream.endText();
            }
            doc.getDocumentInformation().setTitle(Messages.text("aiReportPdf.message2"));var bytes=new ByteArrayOutputStream();doc.save(bytes);return bytes.toByteArray();
        }catch(IOException failure){throw new IllegalStateException("PDF export unavailable",failure);}
    }
    public static String scope(JsonNode filter){return (filter.path("libraryName").isNull()?Messages.text("aiAnalyticsTools.message5"):filter.path("libraryName").asString())+ (filter.path("floor").isNull()?"":" · "+filter.path("floor").asString()+Messages.text("aiReportPdf.message30"))+(filter.path("area").isNull()?"":" · "+switch(filter.path("area").asString()){case "QUIET"->Messages.text("aiReportPdf.message31");case "DISCUSSION"->Messages.text("aiReportPdf.message32");case "COMPUTER"->Messages.text("aiReportPdf.message33");default->"";});}
    private static String quality(JsonNode p){return p.path("quality").isNull()?Messages.text("aiReportPdf.message34"):ReportContent.quality(p);}
    private static String nullable(JsonNode n){return n.isNull()?Messages.text("aiReportPdf.message35"):n.asString();}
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
            ensure(212);y-=12;text(trend.title()+Messages.text("punctuation.openParenthesis")+trend.unit()+Messages.text("punctuation.closeParenthesis"),12,ink);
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
            for (int i = 0; i < 7; i++) {
                String day = Locale.US.equals(Messages.currentLocale())
                        ? java.time.DayOfWeek.of(i + 1).getDisplayName(java.time.format.TextStyle.SHORT, Locale.US)
                        : Messages.text("aiReportPdf.message36") + Messages.text("aiReportPdf.message37").charAt(i);
                label(day, left + i * chartWidth / 6 - 8, bottom - 16, 8, Color.GRAY);
            }
            label(Messages.text("aiReportPdf.message38"),left,bottom-35,8,Color.GRAY);y=bottom-50;
        }
        void label(String text,float x,float yy,float size,Color color)throws IOException{stream.beginText();stream.setFont(font,size);stream.setNonStrokingColor(color);stream.newLineAtOffset(x,yy);stream.showText(text);stream.endText();}
        @Override public void close()throws IOException{stream.close();}
    }
}
