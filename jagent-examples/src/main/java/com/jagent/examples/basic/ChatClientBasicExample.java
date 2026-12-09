package com.jagent.examples.basic;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * ChatClient basics: blocking call and streaming output.
 *
 * <p>Run (any OpenAI-compatible endpoint):
 * <pre>
 * OPENAI_API_KEY=... OPENAI_BASE_URL=... mvn spring-boot:run \
 *   -pl jagent-examples -Dspring-boot.run.main-class=com.jagent.examples.basic.ChatClientBasicExample
 * </pre>
 */
@SpringBootApplication
public class ChatClientBasicExample {

    public static void main(final String[] args) {
        SpringApplication.run(ChatClientBasicExample.class, args);
    }

    @Bean
    CommandLineRunner run(final ChatModel chatModel) {
        return args -> {
            final ChatClient client = ChatClient.builder(chatModel).build();

            // blocking call
            final String answer = client.prompt("用一句话解释什么是函数调用（function calling）").call().content();
            System.out.println("== blocking ==");
            System.out.println(answer);

            // streaming call
            System.out.println("== streaming ==");
            client.prompt("用三句话介绍 JDK 21 虚拟线程").stream().content().doOnNext(System.out::print).blockLast();
            System.out.println();
        };
    }
}
