package com.libseat.ai;

import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import reactor.core.publisher.Flux;

/** Converts the application's text contract to Spring AI without provider-specific types. */
public final class SpringAiGateway implements AiGateway {
    private final ChatClient client;

    public SpringAiGateway(ChatClient client) { this.client = client; }

    @Override
    public Flux<Chunk> stream(List<Turn> turns) {
        var messages = turns.stream().map(turn -> (Message) (turn.role().equals("user")
                ? new UserMessage(turn.content()) : new AssistantMessage(turn.content()))).toList();
        return client.prompt().messages(messages).stream().chatResponse().map(response -> {
            var usage = response.getMetadata().getUsage();
            String text = response.getResult() == null ? "" : response.getResult().getOutput().getText();
            return new Chunk(text == null ? "" : text,
                    usage == null ? 0 : tokens(usage.getPromptTokens()),
                    usage == null ? 0 : tokens(usage.getCompletionTokens()));
        });
    }

    private static int tokens(Integer value) { return value == null ? 0 : value; }
}
