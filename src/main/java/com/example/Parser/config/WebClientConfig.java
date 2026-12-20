package com.example.Parser.config;

import io.micrometer.observation.ObservationRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Билдер WebClient с ObservationRegistry: HTTP-запросы к сайтам вакансий
 * создают клиентские спаны OpenTelemetry и становятся дочерними к спану
 * этапа fetch.
 */
@Configuration
public class WebClientConfig {

    @Bean
    public WebClient.Builder webClientBuilder(ObservationRegistry observationRegistry) {
        return WebClient.builder()
                .observationRegistry(observationRegistry);
    }
}
