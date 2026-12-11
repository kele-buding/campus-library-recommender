package com.campus.library.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("app.cloud.function-graph")
public record FunctionGraphProperties(
        String projectId, String accessKey, String secretKey, String securityToken,
        String purchaseUrn, String remindUrn
) {
    @Override
    public String toString() {
        return "FunctionGraphProperties[redacted]";
    }
}
