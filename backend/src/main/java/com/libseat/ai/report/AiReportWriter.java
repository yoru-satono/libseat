package com.libseat.ai.report;

import java.time.Duration;
import java.util.*;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Provider-neutral, one model request, no tools and no retries. */
@Component
public class AiReportWriter {
    public static final String PROMPT_VERSION="weekly-select-v1";
    public static final String PROMPT_V2="weekly-select-v2";
    public record Result(ReportContent.Selection selection,String model,int inputTokens,int outputTokens) {}
    private final ObjectProvider<ChatModel> models;
    private final ObjectMapper json=new ObjectMapper();
    public AiReportWriter(ObjectProvider<ChatModel> models){this.models=models;}
    public Result write(ReportContent.Document document,Duration timeout) {
        var converter=new org.springframework.ai.converter.BeanOutputConverter<>(ReportContent.Selection.class);
        String instructions=com.libseat.ai.AiText.prompt(document.evidence().has("reportId")?"instructions-v2":"instructions", com.libseat.common.Messages.currentLocale())+converter.getFormat();
        var payload=Map.of("facts",document.facts(),"allowedSuggestions",document.allowedSuggestions());
        var text=new StringBuilder();int[] tokens={0,0};String[] actual={models.getObject().getOptions().getModel()};
        ChatClient.builder(models.getObject()).build().prompt().system(instructions).user(json.writeValueAsString(payload))
                .stream().chatResponse().doOnNext(response -> {
                    if(response.getResult()!=null && response.getResult().getOutput().getText()!=null)text.append(response.getResult().getOutput().getText());
                    if(text.length()>12000)throw new IllegalArgumentException("Report selection too long");
                    var usage=response.getMetadata().getUsage();
                    if(usage!=null){tokens[0]=Math.max(tokens[0],usage.getPromptTokens());tokens[1]=Math.max(tokens[1],usage.getCompletionTokens());}
                    if(response.getMetadata().getModel()!=null && !response.getMetadata().getModel().isBlank())actual[0]=response.getMetadata().getModel();
                }).then().block(timeout);
        String output=text.toString().strip();
        if(output.startsWith("```json") && output.endsWith("```"))output=output.substring(7,output.length()-3).strip();
        try {return new Result(ReportContent.validate(json.readTree(output),document),actual[0],tokens[0],tokens[1]);}
        catch(RuntimeException invalid){throw new IllegalArgumentException("Invalid report selection",invalid);}
    }
}
