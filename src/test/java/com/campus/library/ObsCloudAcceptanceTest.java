package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@EnabledIfEnvironmentVariable(named = "RUN_OBS_CLOUD_TEST", matches = "true")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:obs_cloud_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.seed.default-password=CampusLib#2026"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
class ObsCloudAcceptanceTest {
    private static final String PASSWORD = "CampusLib#2026";
    private static final String ASSETS = "/api/books/{bookId}/assets";
    private static final String ASSET = ASSETS + "/{assetId}";
    private static final String ACCESS = ASSET + "/access";
    private static final String PDF = """
            %PDF-1.4
            1 0 obj
            << /Type /Catalog /Pages 2 0 R >>
            endobj
            2 0 obj
            << /Type /Pages /Kids [3 0 R] /Count 1 >>
            endobj
            3 0 obj
            << /Type /Page /Parent 2 0 R /MediaBox [0 0 72 72] /Resources <<>> >>
            endobj
            xref
            0 4
            0000000000 65535 f\s
            0000000009 00000 n\s
            0000000058 00000 n\s
            0000000115 00000 n\s
            trailer
            << /Size 4 /Root 1 0 R >>
            startxref
            200
            %%EOF
            """;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private SeedDatasetService seedDataset;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    @Test
    @Timeout(420)
    void uploadsReadsAndDeletesCoverAndAttachmentInPrivateBucket() throws Exception {
        seedDataset.seedDataset(true);
        MockHttpSession librarian = login("librarian");
        MockHttpSession student = login("a1");
        String title = "DU-09 cloud " + UUID.randomUUID();
        long bookId = registerBook(librarian, title);
        byte[] cover = png();
        byte[] attachment = PDF.getBytes(StandardCharsets.US_ASCII);
        List<Long> pendingDeletes = new ArrayList<>();

        try (AutoCloseable cleanup = () -> assertAll(pendingDeletes.stream()
                .map(assetId -> () -> deleteAsset(librarian, bookId, assetId)))) {
            long coverId = upload(librarian, bookId, "cover", "cover.png", "image/png", cover);
            pendingDeletes.add(coverId);
            long attachmentId = upload(librarian, bookId, "attachment", "notes.pdf", "application/pdf", attachment);
            pendingDeletes.add(attachmentId);

            mockMvc.perform(get(ASSETS, bookId).session(student))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(2));

            SignedAccess coverAccess = access(student, bookId, coverId);
            SignedAccess attachmentAccess = access(student, bookId, attachmentId);
            assertBytes(coverAccess.uri(), cover);
            assertBytes(attachmentAccess.uri(), attachment);
            assertUnsignedDenied(coverAccess.uri());
            assertUnsignedDenied(attachmentAccess.uri());

            MvcResult catalog = mockMvc.perform(get("/api/books").param("keyword", title).session(student))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].cover_status").value("signed"))
                    .andReturn();
            assertBytes(httpsUri(body(catalog).path("items").path(0).path("cover_url").asText()), cover);

            if ("true".equals(System.getenv("RUN_OBS_CLOUD_EXPIRY_TEST"))) {
                Instant lastExpiry = coverAccess.expiresAt().isAfter(attachmentAccess.expiresAt())
                        ? coverAccess.expiresAt() : attachmentAccess.expiresAt();
                Duration untilExpired = Duration.between(Instant.now(), lastExpiry.plusSeconds(2));
                if (!untilExpired.isNegative()) {
                    Thread.sleep(untilExpired);
                }
                assertThat(fetch(coverAccess.uri()).statusCode()).as("expired cover HTTP status").isEqualTo(403);
                assertThat(fetch(attachmentAccess.uri()).statusCode()).as("expired attachment HTTP status").isEqualTo(403);
                coverAccess = access(student, bookId, coverId);
                attachmentAccess = access(student, bookId, attachmentId);
                assertBytes(coverAccess.uri(), cover);
                assertBytes(attachmentAccess.uri(), attachment);
            }

            deleteAsset(librarian, bookId, coverId);
            pendingDeletes.remove(coverId);
            deleteAsset(librarian, bookId, attachmentId);
            pendingDeletes.remove(attachmentId);
            assertDeleted(student, bookId, coverId, coverAccess.uri());
            assertDeleted(student, bookId, attachmentId, attachmentAccess.uri());
            mockMvc.perform(get(ASSETS, bookId).session(student))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(0));
            mockMvc.perform(get("/api/books").param("keyword", title).session(student))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].cover_status").value("no_cover"));
        }
    }

    private MockHttpSession login(String name) throws Exception {
        MvcResult login = mockMvc.perform(post("/api/auth/login")
                        .with(csrf(mockMvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("loginName", name, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) login.getRequest().getSession(false);
    }

    private long registerBook(MockHttpSession librarian, String title) throws Exception {
        MvcResult created = mockMvc.perform(post("/api/books")
                        .with(csrf(mockMvc, librarian))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", title, "category", "测试", "totalCount", 1))))
                .andExpect(status().isCreated())
                .andReturn();
        return body(created).path("book_id").asLong();
    }

    private long upload(MockHttpSession librarian, long bookId, String kind, String name, String type, byte[] bytes)
            throws Exception {
        MvcResult uploaded = mockMvc.perform(multipart(ASSETS, bookId)
                        .file(new MockMultipartFile("file", name, type, bytes))
                        .param("kind", kind)
                        .with(csrf(mockMvc, librarian)))
                .andExpect(status().isCreated())
                .andReturn();
        return body(uploaded).path("asset_id").asLong();
    }

    private SignedAccess access(MockHttpSession student, long bookId, long assetId) throws Exception {
        Instant requestedAt = Instant.now();
        MvcResult result = mockMvc.perform(get(ACCESS, bookId, assetId).session(student))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode signed = body(result);
        Instant expiresAt = OffsetDateTime.parse(signed.path("expires_at").asText()).toInstant();
        assertThat(expiresAt).isBetween(requestedAt.plusSeconds(298), Instant.now().plusSeconds(302));
        return new SignedAccess(httpsUri(signed.path("url").asText()), expiresAt);
    }

    private void deleteAsset(MockHttpSession librarian, long bookId, long assetId) throws Exception {
        mockMvc.perform(delete(ASSET, bookId, assetId).with(csrf(mockMvc, librarian)))
                .andExpect(status().isNoContent());
    }

    private void assertDeleted(MockHttpSession student, long bookId, long assetId, URI previousUrl) throws Exception {
        mockMvc.perform(get(ACCESS, bookId, assetId).session(student)).andExpect(status().isNotFound());
        assertThat(fetch(previousUrl).statusCode()).as("deleted object HTTP status").isIn(403, 404);
    }

    private void assertBytes(URI signedUrl, byte[] bytes) throws Exception {
        HttpResponse<byte[]> downloaded = fetch(signedUrl);
        assertThat(downloaded.statusCode()).as("signed object HTTP status").isEqualTo(200);
        assertThat(Arrays.equals(downloaded.body(), bytes)).as("uploaded and downloaded bytes match").isTrue();
    }

    private void assertUnsignedDenied(URI signedUrl) throws Exception {
        URI unsignedUrl = URI.create(signedUrl.toASCIIString().split("\\?", 2)[0]);
        assertThat(fetch(unsignedUrl).statusCode()).as("unsigned object HTTP status").isIn(403, 404);
    }

    private HttpResponse<byte[]> fetch(URI uri) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(20))
                .header("Cache-Control", "no-cache")
                .GET()
                .build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException ex) {
            throw new AssertionError("OBS HTTP request failed: " + ex.getClass().getSimpleName());
        }
    }

    private static URI httpsUri(String address) {
        try {
            URI uri = URI.create(address);
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getRawQuery() != null) {
                return uri;
            }
        } catch (IllegalArgumentException ex) {
            // Do not include signed URLs in failure output.
        }
        throw new AssertionError("Expected a signed HTTPS URL from OBS");
    }

    private JsonNode body(MvcResult result) throws IOException {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private static byte[] png() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return bytes.toByteArray();
    }

    private record SignedAccess(URI uri, Instant expiresAt) {
    }
}
