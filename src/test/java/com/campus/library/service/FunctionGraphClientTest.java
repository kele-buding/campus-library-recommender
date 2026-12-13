package com.campus.library.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.campus.library.config.AppProperties;
import com.campus.library.config.FunctionGraphProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.huaweicloud.sdk.core.auth.BasicCredentials;
import com.huaweicloud.sdk.functiongraph.v2.FunctionGraphAsyncClient;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class FunctionGraphClientTest {
    private static final String PROJECT_ID = "01234567890123456789012345678901";
    private static final String PURCHASE_URN = "urn:fss:cn-north-4:" + PROJECT_ID + ":function:default:library-purchase:latest";

    @Test
    void invokesPurchaseThroughSdkAndEnforcesBudgetBeforeSendingAnotherRequest() throws Exception {
        ObjectMapper json = new ObjectMapper();
        var requests = new CopyOnWriteArrayList<CapturedRequest>();
        HttpServer functionGraph = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        functionGraph.createContext("/", exchange -> {
            try (exchange) {
                requests.add(new CapturedRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("X-CFF-Request-Version"),
                        json.readTree(exchange.getRequestBody())));
                String result = json.writeValueAsString(Map.of("book_id", 115, "version", 4, "suggested_qty", 2));
                byte[] response = json.writeValueAsBytes(Map.of("status", 200, "result", result));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });

        EmbeddedDatabase database = new EmbeddedDatabaseBuilder().generateUniqueName(true)
                .setType(EmbeddedDatabaseType.H2).build();
        try {
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/h2/V3__cloud_invocation_budget.sql"))
                    .execute(database);
            JdbcTemplate jdbc = new JdbcTemplate(database);
            AppProperties app = new AppProperties();
            app.getCloud().setMockMode(false);
            app.getCloud().setMonthlyBudgetLimit(1);
            var config = new FunctionGraphProperties(PROJECT_ID, "fake-ak", "fake-sk", "", PURCHASE_URN, "");
            var credentials = new BasicCredentials().withProjectId(PROJECT_ID)
                    .withAk(config.accessKey()).withSk(config.secretKey());
            functionGraph.start();
            var sdk = FunctionGraphAsyncClient.newBuilder()
                    .withCredential(credentials)
                    .withEndpoint("http://127.0.0.1:" + functionGraph.getAddress().getPort())
                    .build();
            var client = new FunctionGraphClient(app, config, new CloudInvocationBudget(jdbc, app), json, sdk);
            Map<String, Integer> snapshot = Map.of("book_id", 115, "version", 4,
                    "reservation_count", 3, "available_count", 1);

            assertThat(client.invoke("purchase", snapshot, Suggestion.class)).isEqualTo(new Suggestion(115, 4, 2));
            assertThatThrownBy(() -> client.invoke("purchase", snapshot, Suggestion.class))
                    .isInstanceOf(IOException.class).hasMessageContaining("budget exhausted");
            assertThat(jdbc.queryForObject("SELECT used_count FROM cloud_invocation_budget WHERE singleton_id = 1",
                    Integer.class)).isEqualTo(1);
            assertThat(requests).containsExactly(new CapturedRequest("POST",
                    "/v2/" + PROJECT_ID + "/fgs/functions/" + PURCHASE_URN + "/invocations", "v0",
                    json.valueToTree(Map.of("op", "purchase", "book_id", 115, "version", 4,
                            "reservation_count", 3, "available_count", 1))));
        } finally {
            functionGraph.stop(0);
            database.shutdown();
        }
    }

    private record CapturedRequest(String method, String path, String protocolVersion, JsonNode body) {}

    private record Suggestion(@JsonProperty("book_id") long bookId, long version,
                              @JsonProperty("suggested_qty") int suggestedQuantity) {}
}
