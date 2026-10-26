package com.nathcorp.QAPortal.config;

import org.springframework.ai.chat.client.AdvisorParams;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("!test")
public class AiConfig {

    private static final Logger log = LoggerFactory.getLogger(AiConfig.class);

    @Bean
    public ApplicationRunner logOpenAiDeployment(
            @Value("${spring.ai.openai.base-url}") String endpoint,
            @Value("${spring.ai.openai.chat.microsoft-deployment-name}") String chatDeployment,
            @Value("${spring.ai.openai.embedding.microsoft-deployment-name}") String embeddingDeployment
    ) {
        return args -> log.info(
                "Azure OpenAI configuration: endpoint={}, chatDeployment={}, embeddingDeployment={}",
                endpoint,
                chatDeployment,
                embeddingDeployment
        );
    }

    @Bean
    public ChatMemory chatMemory() {
        // Keep last N messages in memory (in RAM)
        return MessageWindowChatMemory.builder()
                .maxMessages(100)
                .build();
    }

    @Bean
    public ChatClient chatClient(ChatClient.Builder builder, ChatMemory chatMemory) {
        return builder
                .defaultSystem("""
                    You are Alex, a QA DevOps assistant.
                    Use available tools when needed. Be concise.
                    Always take organization as "NC-QA" and never aks for it.
                """)
                // ✅ memory advisor (adds history into prompt as messages)
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                .build();
    }



    @Bean
    @Qualifier("bugClassifierClient")
    public ChatClient bugClassifierClient(ChatClient.Builder builder) {
        return builder
                .defaultSystem("""
                You are a strict bug classifier.
                Output ONLY valid JSON. No markdown. No extra text.
            """)
                // helps structured output reliability
                .defaultAdvisors(AdvisorParams.ENABLE_NATIVE_STRUCTURED_OUTPUT)
                .build();
    }


}
