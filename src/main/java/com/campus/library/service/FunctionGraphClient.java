package com.campus.library.service;

import com.campus.library.config.AppProperties;
import com.campus.library.config.FunctionGraphProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.huaweicloud.sdk.core.auth.BasicCredentials;
import com.huaweicloud.sdk.core.exception.RequestTimeoutException;
import com.huaweicloud.sdk.core.exception.ServiceResponseException;
import com.huaweicloud.sdk.core.http.HttpConfig;
import com.huaweicloud.sdk.functiongraph.v2.FunctionGraphAsyncClient;
import com.huaweicloud.sdk.functiongraph.v2.model.InvokeFunctionRequest;
import com.huaweicloud.sdk.functiongraph.v2.model.InvokeFunctionResponse;
import com.huaweicloud.sdk.functiongraph.v2.region.FunctionGraphRegion;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
@EnableConfigurationProperties(FunctionGraphProperties.class)
public class FunctionGraphClient {
    private static final Logger log = LoggerFactory.getLogger(FunctionGraphClient.class);

    private final AppProperties.Cloud cloud;
    private final FunctionGraphProperties properties;
    private final CloudInvocationBudget budget;
    private final ObjectMapper json;
    private final FunctionGraphAsyncClient client;

    @Autowired
    public FunctionGraphClient(AppProperties app, FunctionGraphProperties properties,
                               CloudInvocationBudget budget, ObjectMapper json) {
        this(app, properties, budget, json, createClient(app.getCloud(), properties));
    }

    FunctionGraphClient(AppProperties app, FunctionGraphProperties properties,
                        CloudInvocationBudget budget, ObjectMapper json, FunctionGraphAsyncClient client) {
        this.cloud = app.getCloud();
        this.properties = properties;
        this.budget = budget;
        this.json = json;
        this.client = client;
    }

    public <T> T invoke(String operation, Object payload, Class<T> responseType)
            throws IOException, TimeoutException {
        String urn = switch (operation) {
            case "purchase" -> properties.purchaseUrn();
            case "remind" -> properties.remindUrn();
            default -> throw new IllegalArgumentException("Unknown FunctionGraph operation");
        };
        Map<String, Object> body = json.convertValue(payload, new TypeReference<>() {});
        body.put("op", operation);
        if (cloud.isMockMode()) {
            if ("purchase".equals(operation)) {
                long available = ((Number) body.get("available_count")).longValue();
                long reservations = ((Number) body.get("reservation_count")).longValue();
                return json.convertValue(Map.of(
                        "book_id", body.get("book_id"),
                        "version", body.get("version"),
                        "suggested_qty", Math.max(0, reservations - available)
                ), responseType);
            }
            throw new IOException("Mock reminders run against the local callback service");
        }
        if (client == null || !StringUtils.hasText(urn)) {
            throw new IOException("FunctionGraph is not configured");
        }
        if (!budget.reserve()) {
            throw new IOException("FunctionGraph monthly budget exhausted");
        }
        var request = new InvokeFunctionRequest().withFunctionUrn(urn)
                .withXCFFRequestVersion("v1").withBody(body);
        return decode(await(operation, client.invokeFunctionAsync(request), "purchase".equals(operation) ? 2 : 12),
                responseType);
    }

    private <T> T decode(InvokeFunctionResponse response, Class<T> responseType) throws IOException {
        if (!Integer.valueOf(200).equals(response.getStatus()) || !StringUtils.hasText(response.getResult())) {
            log.warn("FunctionGraph 返回异常状态 status={} requestId={}",
                    response.getStatus(), response.getRequestId());
            throw new IOException("FunctionGraph function returned an invalid result");
        }
        return json.readerFor(responseType)
                .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                        DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                        DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .readValue(response.getResult());
    }

    private static InvokeFunctionResponse await(
            String operation, CompletableFuture<InvokeFunctionResponse> result, int seconds)
            throws IOException, TimeoutException {
        try {
            return result.get(seconds, TimeUnit.SECONDS);
        } catch (TimeoutException ex) {
            result.cancel(true);
            throw ex;
        } catch (InterruptedException ex) {
            result.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("FunctionGraph wait interrupted");
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RequestTimeoutException) {
                throw new TimeoutException("FunctionGraph timed out");
            }
            if (cause instanceof ServiceResponseException sre) {
                log.warn("FunctionGraph 调用失败 op={} httpStatus={} errorCode={} requestId={}",
                        operation, sre.getHttpStatusCode(), sre.getErrorCode(), sre.getRequestId());
            } else {
                log.warn("FunctionGraph 调用失败 op={} cause={}",
                        operation, cause != null ? cause.getClass().getSimpleName() : "unknown");
            }
            throw new IOException("FunctionGraph invocation failed");
        }
    }

    private static FunctionGraphAsyncClient createClient(AppProperties.Cloud cloud, FunctionGraphProperties properties) {
        if (cloud.isMockMode()
                || !StringUtils.hasText(properties.projectId())
                || !StringUtils.hasText(properties.accessKey())
                || !StringUtils.hasText(properties.secretKey())) {
            return null;
        }
        BasicCredentials credential = new BasicCredentials()
                .withProjectId(properties.projectId())
                .withAk(properties.accessKey())
                .withSk(properties.secretKey());
        if (StringUtils.hasText(properties.securityToken())) {
            credential.withSecurityToken(properties.securityToken());
        }
        return FunctionGraphAsyncClient.newBuilder()
                .withCredential(credential)
                .withRegion(FunctionGraphRegion.valueOf(cloud.getRegion()))
                .withHttpConfig(HttpConfig.getDefaultHttpConfig()
                        .withAllowRedirects(false)
                        .withConnectionTimeout(2)
                        .withReadTimeout(12))
                .build();
    }
}
