package com.interviewvault.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(Jwt jwt, Cors cors, Content content, Auth auth) {

    public record Jwt(String secret, String issuer, Duration accessTtl, Duration refreshTtl) {}

    public record Cors(List<String> allowedOrigins) {}

    public record Content(String path, boolean importOnStartup, boolean prune) {}

    public record Auth(boolean refreshCookieSecure, String bootstrapAdminEmail) {}
}
