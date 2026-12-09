package com.jagent.examples.structured;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.util.List;

/**
 * Structured output: bind the model answer to a typed bean via
 * {@code ChatClient.call().entity(...)}, which drives the provider's structured
 * output mode (JSON schema response format) and converts the result.
 */
@SpringBootApplication
public class StructuredOutputExample {

    /** Target structure: extracted review data. */
    public record Review(String title, int rating, List<String> pros, List<String> cons) {
    }

    public static void main(final String[] args) {
        SpringApplication.run(StructuredOutputExample.class, args);
    }

    @Bean
    CommandLineRunner run(final ChatModel chatModel) {
        return args -> {
            final ChatClient client = ChatClient.builder(chatModel).build();
            final Review review = client.prompt("""
                            基于以下用户反馈提取结构化信息：
                            「这个键盘手感不错，但键帽容易打油。物流很快。总体 4 分。」
                            """)
                    .call().entity(Review.class);
            System.out.println("== structured output ==");
            System.out.println("title=" + review.title());
            System.out.println("rating=" + review.rating());
            System.out.println("pros=" + review.pros());
            System.out.println("cons=" + review.cons());
        };
    }
}
