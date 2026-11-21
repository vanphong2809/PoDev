package com.interviewvault.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfig {

    /** Inject Clock để dễ kiểm thử thời gian (SRS, token hết hạn). */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
