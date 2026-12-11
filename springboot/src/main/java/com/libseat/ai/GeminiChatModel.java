package com.libseat.ai;

import java.util.*;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.metadata.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.google.genai.metadata.GoogleGenAiUsage;
import org.springframework.beans.factory.DisposableBean;
import reactor.core.publisher.Flux;

/** Normalize before ToolCallingAdvisor aggregation; signatures remain inside the current model loop. */
final class GeminiChatModel implements ChatModel, DisposableBean {
    private final ChatModel delegate;
    GeminiChatModel(ChatModel delegate){this.delegate=delegate;}
    @Override public ChatOptions getOptions(){return new GeminiChatOptions((org.springframework.ai.google.genai.GoogleGenAiChatOptions)delegate.getOptions());}
    private Prompt prepare(Prompt prompt){
        var options=prompt.getOptions()==null?delegate.getOptions():prompt.getOptions();
        // Knowledge evidence and action receipts add system messages; Google accepts only one.
        var systems = new ArrayList<String>();
        var messages = new ArrayList<Message>();
        for (var message : prompt.getInstructions()) {
            if (message instanceof SystemMessage system) systems.add(system.getText());
            else messages.add(message);
        }
        if (!systems.isEmpty()) messages.addFirst(new SystemMessage(String.join("\n\n", systems)));
        return new Prompt(messages,new GeminiChatOptions((org.springframework.ai.google.genai.GoogleGenAiChatOptions)options));
    }
    @Override public ChatResponse call(Prompt prompt){return normalize(delegate.call(prepare(prompt)));}
    @Override public Flux<ChatResponse> stream(Prompt prompt){return delegate.stream(prepare(prompt)).map(GeminiChatModel::normalize);}
    static ChatResponse normalize(ChatResponse response){
        var text=new StringBuilder();var calls=new ArrayList<AssistantMessage.ToolCall>();var properties=new HashMap<String,Object>();
        ChatGenerationMetadata generationMetadata=ChatGenerationMetadata.NULL;
        for(var generation:response.getResults()){
            var message=generation.getOutput();generationMetadata=generation.getMetadata();
            message.getMetadata().forEach(properties::putIfAbsent);
            if(!Boolean.TRUE.equals(message.getMetadata().get(GoogleGenAiChatModel.THOUGHT_METADATA_KEY)) && message.getText()!=null)
                text.append(message.getText());
            calls.addAll(message.getToolCalls());
        }
        properties.put(GoogleGenAiChatModel.THOUGHT_METADATA_KEY,false);
        var usage=response.getMetadata().getUsage();
        if(usage instanceof GoogleGenAiUsage google){
            int output=google.getCompletionTokens()+(google.getThoughtsTokenCount()==null?0:google.getThoughtsTokenCount());
            usage=new DefaultUsage(google.getPromptTokens(),output,google.getTotalTokens(),google.getNativeUsage(),
                    google.getCacheReadInputTokens(),google.getCacheWriteInputTokens());
        }
        var old=response.getMetadata();
        var metadata=ChatResponseMetadata.builder().id(old.getId()).model(old.getModel()).rateLimit(old.getRateLimit())
                .promptMetadata(old.getPromptMetadata()).usage(usage).build();
        var message=AssistantMessage.builder().content(text.toString()).toolCalls(calls).properties(properties).build();
        return new ChatResponse(List.of(new Generation(message,generationMetadata)),metadata);
    }
    @Override public void destroy() throws Exception {if(delegate instanceof DisposableBean disposable)disposable.destroy();}
}
