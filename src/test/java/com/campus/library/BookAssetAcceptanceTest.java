package com.campus.library;

import static com.campus.library.ApiTestSession.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.campus.library.mapper.AssetMapper;
import com.campus.library.mapper.BookMapper;
import com.campus.library.runner.SeedDatasetRunner;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

@SpringBootTest(properties = {
        "app.cloud.obs.enabled=true",
        "app.cloud.obs.bucket=du09-test-bucket",
        "app.cloud.obs.access-key=du09-test-access-key",
        "app.cloud.obs.secret-key=du09-test-secret-key",
        "app.cloud.obs.security-token=",
        "app.cloud.obs.max-cover-size=2MB",
        "app.seed.default-password=CampusLib#2026",
        "spring.datasource.url=jdbc:h2:mem:book_asset_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BookAssetAcceptanceTest {

    private static final String BOOK_TITLE = "OBS 素材验收";
    private static final String ASSETS = "/api/books/{bookId}/assets";
    private static final String ASSET = ASSETS + "/{assetId}";
    private static final String ACCESS = ASSET + "/access";
    private static final String DEFAULT_PWD = "CampusLib#2026";
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC");
    private static final byte[] PDF = "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
    private static final String BUCKET_PATH = "/du09-test-bucket/";
    private static final String ACCESS_KEY = "du09-test-access-key";
    // The OBS SDK uses path-style V2 authentication for its IPv4 endpoints.
    private static final String SIGNED_ACCESS_KEY = "AWSAccessKeyId";
    private static final Map<String, StoredObject> OBJECTS = new ConcurrentHashMap<>();
    private static final AtomicInteger HEAD_REQUESTS = new AtomicInteger();
    private static HttpServer obs;
    private static volatile String rejectedDeletePath;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SeedDatasetService seedDatasetService;
    @Autowired
    private SeedDatasetRunner seedDatasetRunner;
    @Autowired
    private AssetMapper assetMapper;
    @Autowired
    private BookMapper bookMapper;

    @DynamicPropertySource
    static void obsEndpoint(DynamicPropertyRegistry properties) throws IOException {
        obs = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        obs.createContext(BUCKET_PATH, BookAssetAcceptanceTest::handleObs);
        obs.start();
        properties.add("app.cloud.obs.endpoint", () -> "http://127.0.0.1:" + obs.getAddress().getPort());
    }

    @AfterAll
    static void stopObs() {
        if (obs != null) {
            obs.stop(0);
        }
    }

    @BeforeEach
    void resetDataset() {
        OBJECTS.clear();
        HEAD_REQUESTS.set(0);
        rejectedDeletePath = null;
        seedDatasetService.seedDataset(true);
    }

    @Test
    void catalogReturnsBeforeFetchingSeedCoversFromObs() throws Exception {
        JsonNode catalog = read(mockMvc.perform(get("/api/books").session(login("a1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(15))
                .andExpect(jsonPath("$.items[0].book_id").value(101))
                .andExpect(jsonPath("$.items[0].cover_status").value("signed"))
                .andReturn());

        assertThat(HEAD_REQUESTS.get()).isZero();
        URI missingCoverUrl = URI.create(catalog.path("items").get(0).path("cover_url").asText());
        assertThat(download(missingCoverUrl).statusCode()).isEqualTo(404);
    }

    @Test
    void coverAndAttachmentRoundTripThroughTheBookApi() throws Exception {
        MockHttpSession librarian = login("librarian");
        MockHttpSession student = login("a1");
        long bookId = registerBook(librarian);

        long coverId = upload(librarian, bookId, "cover", "封面.png", "image/png", PNG);
        long attachmentId = upload(librarian, bookId, "attachment", "syllabus.pdf", "application/pdf", PDF);
        long duplicateNameId = upload(librarian, bookId, "attachment", "syllabus.pdf", "application/pdf", PDF);
        assertThat(bookMapper.selectById(bookId).getCoverAssetId()).isEqualTo(coverId);
        assertThat(assetMapper.selectById(attachmentId).getObjectKey())
                .isNotEqualTo(assetMapper.selectById(duplicateNameId).getObjectKey());

        mockMvc.perform(get(ASSETS, bookId).session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3));

        mockMvc.perform(get("/api/books").param("keyword", BOOK_TITLE).session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].cover_asset_id").value(coverId))
                .andExpect(jsonPath("$.items[0].cover_status").value("signed"))
                .andExpect(jsonPath("$.items[0].cover_url").isNotEmpty());

        URI coverUrl = signedGetLink(student, bookId, coverId);
        URI attachmentUrl = signedGetLink(student, bookId, attachmentId);
        HttpResponse<byte[]> cover = download(coverUrl);
        HttpResponse<byte[]> attachment = download(attachmentUrl);
        assertThat(cover.statusCode()).isEqualTo(200);
        assertThat(cover.body()).isEqualTo(PNG);
        assertThat(cover.headers().firstValue("Content-Type")).contains("image/png");
        assertThat(attachment.statusCode()).isEqualTo(200);
        assertThat(attachment.body()).isEqualTo(PDF);
        assertThat(attachment.headers().firstValue("Content-Type")).contains("application/pdf");
        assertThat(attachment.headers().firstValue("Content-Disposition").orElseThrow())
                .startsWith("attachment;").contains("syllabus.pdf");
        assertThat(download(URI.create(obsOrigin() + coverUrl.getRawPath())).statusCode()).isEqualTo(403);

        remove(librarian, bookId, attachmentId);
        remove(librarian, bookId, coverId);

        assertThat(download(coverUrl).statusCode()).isEqualTo(404);
        assertThat(download(attachmentUrl).statusCode()).isEqualTo(404);
        assertThat(assetMapper.selectById(attachmentId)).isNull();
        assertThat(assetMapper.selectById(coverId)).isNull();
        assertThat(bookMapper.selectById(bookId).getCoverAssetId()).isNull();
        mockMvc.perform(get(ACCESS, bookId, attachmentId).session(student)).andExpect(status().isNotFound());
        mockMvc.perform(get(ASSETS, bookId).session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].asset_id").value(duplicateNameId));
        mockMvc.perform(get("/api/books").param("keyword", BOOK_TITLE).session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].cover_status").value("no_cover"))
                .andExpect(jsonPath("$.items[0].cover_placeholder").value(true));
    }

    @Test
    void uploadRequiresLibrarianCsrfAndValidFileAndAccessIsScopedToBook() throws Exception {
        MockHttpSession librarian = login("librarian");
        MockHttpSession student = login("a1");
        long bookId = registerBook(librarian);

        mockMvc.perform(get(ASSETS, bookId)).andExpect(status().isUnauthorized());
        mockMvc.perform(uploadRequest(bookId, "cover", "cover.png", "image/png", PNG).with(csrf(mockMvc, student)))
                .andExpect(status().isForbidden());
        mockMvc.perform(uploadRequest(bookId, "cover", "cover.png", "image/png", PNG).session(librarian))
                .andExpect(status().isForbidden());
        mockMvc.perform(uploadRequest(bookId, "cover", "cover.png", "image/png", PDF).with(csrf(mockMvc, librarian)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(uploadRequest(bookId, "attachment", "program.exe", "application/octet-stream", PNG)
                        .with(csrf(mockMvc, librarian)))
                .andExpect(status().isBadRequest());
        byte[] oversizedCover = new byte[2 * 1024 * 1024 + 1];
        System.arraycopy(PNG, 0, oversizedCover, 0, PNG.length);
        mockMvc.perform(uploadRequest(bookId, "cover", "cover.png", "image/png", oversizedCover)
                        .with(csrf(mockMvc, librarian)))
                .andExpect(status().is(413));

        mockMvc.perform(get(ASSETS, bookId).session(student))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
        assertThat(OBJECTS).isEmpty();

        long assetId = upload(librarian, bookId, "cover", "cover.png", "image/png", PNG);
        mockMvc.perform(get(ACCESS, 101, assetId).session(student)).andExpect(status().isNotFound());
        mockMvc.perform(delete(ASSET, 101, assetId).with(csrf(mockMvc, librarian))).andExpect(status().isNotFound());
        mockMvc.perform(delete(ASSET, bookId, assetId).with(csrf(mockMvc, student))).andExpect(status().isForbidden());
        signedGetLink(student, bookId, assetId);
    }

    @Test
    void rejectedObsDeleteKeepsTheCoverAvailableUntilDeleteIsRetried() throws Exception {
        MockHttpSession librarian = login("librarian");
        long bookId = registerBook(librarian);
        long coverId = upload(librarian, bookId, "cover", "cover.png", "image/png", PNG);
        URI coverUrl = signedGetLink(librarian, bookId, coverId);

        rejectedDeletePath = coverUrl.getPath();
        mockMvc.perform(delete(ASSET, bookId, coverId).with(csrf(mockMvc, librarian)))
                .andExpect(status().is5xxServerError());
        assertThat(bookMapper.selectById(bookId).getCoverAssetId()).isEqualTo(coverId);
        assertThat(assetMapper.selectById(coverId)).isNotNull();
        assertThat(download(coverUrl).body()).isEqualTo(PNG);

        rejectedDeletePath = null;
        remove(librarian, bookId, coverId);
        assertThat(download(coverUrl).statusCode()).isEqualTo(404);
    }

    @Test
    void optInSeedPublishesDemoFilesAndPreservesExistingObjects() throws Exception {
        var args = new DefaultApplicationArguments("--seed-obs-demo");
        seedDatasetRunner.run(args);

        var coverPaths = LongStream.rangeClosed(101, 115)
                .mapToObj(bookId -> BUCKET_PATH + "private/books/" + bookId + "/cover.png")
                .toList();
        String syllabusPath = BUCKET_PATH + "private/books/101/syllabus.pdf";
        var expectedPaths = new ArrayList<>(coverPaths);
        expectedPaths.add(syllabusPath);
        assertThat(OBJECTS.keySet()).containsExactlyInAnyOrderElementsOf(expectedPaths);
        for (String path : coverPaths) {
            StoredObject cover = OBJECTS.get(path);
            assertThat(cover.contentType()).isEqualTo("image/png");
            assertThat(ImageIO.read(new ByteArrayInputStream(cover.body()))).isNotNull();
        }
        StoredObject syllabus = OBJECTS.get(syllabusPath);
        assertThat(syllabus.contentType()).isEqualTo("application/pdf");
        assertThat(new String(syllabus.body(), StandardCharsets.US_ASCII))
                .startsWith("%PDF-1.4\n").contains("Software Engineering - Demo Syllabus", "startxref");

        OBJECTS.put(coverPaths.getFirst(), new StoredObject(PNG, "image/png", null));
        var originals = Map.copyOf(OBJECTS);
        seedDatasetRunner.run(args);
        assertThat(OBJECTS).isEqualTo(originals);

        JsonNode catalog = read(mockMvc.perform(get("/api/books").param("size", "1").session(login("a1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].book_id").value(101))
                .andExpect(jsonPath("$.items[0].cover_status").value("signed"))
                .andReturn());
        HttpResponse<byte[]> cover = download(URI.create(catalog.path("items").get(0).path("cover_url").asText()));
        assertThat(cover.statusCode()).isEqualTo(200);
        assertThat(cover.body()).isEqualTo(PNG);
    }

    private URI signedGetLink(MockHttpSession reader, long bookId, long assetId) throws Exception {
        Instant beforeRequest = Instant.now();
        JsonNode body = read(mockMvc.perform(get(ACCESS, bookId, assetId).session(reader))
                .andExpect(status().isOk())
                .andReturn());
        URI url = URI.create(body.path("url").asText());
        assertThat(url.getHost()).isEqualTo("127.0.0.1");
        assertThat(url.getPort()).isEqualTo(obs.getAddress().getPort());
        assertThat(url.getPath()).isEqualTo(BUCKET_PATH + assetMapper.selectById(assetId).getObjectKey());
        Instant expiresAt = OffsetDateTime.parse(body.path("expires_at").asText()).toInstant();
        assertThat(expiresAt).isBetween(beforeRequest.plusSeconds(298), Instant.now().plusSeconds(300));
        Map<String, String> query = queryParameters(url);
        assertThat(query).containsEntry(SIGNED_ACCESS_KEY, ACCESS_KEY);
        assertThat(query.get("Signature")).isNotBlank();
        assertThat(Long.parseLong(query.get("Expires"))).isCloseTo(expiresAt.getEpochSecond(), within(1L));
        return url;
    }

    private long upload(MockHttpSession librarian, long bookId, String kind, String name, String mediaType, byte[] bytes)
            throws Exception {
        return read(mockMvc.perform(uploadRequest(bookId, kind, name, mediaType, bytes).with(csrf(mockMvc, librarian)))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.book_id").value(bookId))
                        .andExpect(jsonPath("$.kind").value(kind))
                        .andExpect(jsonPath("$.original_name").value(name))
                        .andExpect(jsonPath("$.content_type").value(mediaType))
                        .andExpect(jsonPath("$.object_key").doesNotExist())
                        .andReturn())
                .path("asset_id").asLong();
    }

    private MockMultipartHttpServletRequestBuilder uploadRequest(
            long bookId, String kind, String name, String mediaType, byte[] bytes) {
        var request = multipart(ASSETS, bookId).file(new MockMultipartFile("file", name, mediaType, bytes));
        request.param("kind", kind);
        return request;
    }

    private void remove(MockHttpSession librarian, long bookId, long assetId) throws Exception {
        mockMvc.perform(delete(ASSET, bookId, assetId).with(csrf(mockMvc, librarian)))
                .andExpect(status().isNoContent());
    }

    private long registerBook(MockHttpSession librarian) throws Exception {
        return read(mockMvc.perform(post("/api/books")
                        .with(csrf(mockMvc, librarian))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("title", BOOK_TITLE, "category", "测试", "totalCount", 1))))
                        .andExpect(status().isCreated())
                        .andReturn())
                .path("book_id").asLong();
    }

    private MockHttpSession login(String loginName) throws Exception {
        var result = mockMvc.perform(post("/api/auth/login")
                        .with(csrf(mockMvc, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("loginName", loginName, "password", DEFAULT_PWD))))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private JsonNode read(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsByteArray());
    }

    private static void handleObs(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if ("GET".equals(method)) {
                handleSignedGet(exchange, OBJECTS.get(path));
                return;
            }
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            if (authorization == null || !authorization.startsWith("AWS " + ACCESS_KEY + ":")) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            switch (method) {
                case "PUT" -> {
                    if (OBJECTS.containsKey(path)
                            && "true".equals(exchange.getRequestHeaders().getFirst("x-obs-forbid-overwrite"))) {
                        exchange.sendResponseHeaders(409, -1);
                        return;
                    }
                    OBJECTS.put(path, new StoredObject(exchange.getRequestBody().readAllBytes(),
                            exchange.getRequestHeaders().getFirst("Content-Type"),
                            exchange.getRequestHeaders().getFirst("Content-Disposition")));
                    exchange.getResponseHeaders().set("ETag", "\"fixture-etag\"");
                    exchange.sendResponseHeaders(200, -1);
                }
                case "HEAD" -> {
                    HEAD_REQUESTS.incrementAndGet();
                    exchange.sendResponseHeaders(OBJECTS.containsKey(path) ? 200 : 404, -1);
                }
                case "DELETE" -> {
                    if (path.equals(rejectedDeletePath)) {
                        exchange.sendResponseHeaders(403, -1);
                    } else {
                        OBJECTS.remove(path);
                        exchange.sendResponseHeaders(204, -1);
                    }
                }
                default -> exchange.sendResponseHeaders(405, -1);
            }
        }
    }

    private static void handleSignedGet(HttpExchange exchange, StoredObject object) throws IOException {
        Map<String, String> query = queryParameters(exchange.getRequestURI());
        if (!ACCESS_KEY.equals(query.get(SIGNED_ACCESS_KEY)) || query.getOrDefault("Signature", "").isBlank()
                || Long.parseLong(query.getOrDefault("Expires", "0")) <= Instant.now().getEpochSecond()) {
            exchange.sendResponseHeaders(403, -1);
        } else if (object == null) {
            exchange.sendResponseHeaders(404, -1);
        } else {
            exchange.getResponseHeaders().set("Content-Type", object.contentType());
            if (object.contentDisposition() != null) {
                exchange.getResponseHeaders().set("Content-Disposition", object.contentDisposition());
            }
            exchange.sendResponseHeaders(200, object.body().length);
            exchange.getResponseBody().write(object.body());
        }
    }

    private static Map<String, String> queryParameters(URI uri) {
        String query = uri.getRawQuery();
        if (query == null) {
            return Map.of();
        }
        return Arrays.stream(query.split("&"))
                .map(parameter -> parameter.split("=", 2))
                .collect(Collectors.toMap(parameter -> parameter[0],
                        parameter -> URLDecoder.decode(parameter[1], StandardCharsets.UTF_8)));
    }

    private static String obsOrigin() {
        return "http://127.0.0.1:" + obs.getAddress().getPort();
    }

    private static HttpResponse<byte[]> download(URI url) throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
        }
    }

    private record StoredObject(byte[] body, String contentType, String contentDisposition) {}
}
