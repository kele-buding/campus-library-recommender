package com.campus.library;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

import com.campus.library.exception.GlobalExceptionHandler;
import com.campus.library.service.SeedDatasetService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RoleAWeek3AcceptanceTest {
    private static final String STUDENT = "a1";
    private static final String LIBRARIAN = "librarian";
    private static final String BUYER = "buyer";
    private static final String SYSADMIN = "sysadmin";
    private static final List<String> LOGINS = List.of(STUDENT, LIBRARIAN, BUYER, SYSADMIN);
    private static final String REQUEST_ID_HEADER = "X-Request-Id";
    private static final String LOGIN = "/api/auth/login";
    private static final String LOGOUT = "/api/auth/logout";
    private static final String ME = "/api/auth/me";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private SeedDatasetService seedDatasetService;

    @BeforeEach
    void resetDataset() {
        seedDatasetService.seedDataset(true);
    }

    @Test
    void roleMatrixCoversEveryCurrentProtectedOperation() throws Exception {
        var sessions = new LinkedHashMap<String, ApiTestSession>();
        for (String loginName : LOGINS) {
            sessions.put(loginName, authenticate(loginName));
        }
        var student = mockMvc.perform(get(ME).session(sessions.get(STUDENT).session()))
                .andExpect(status().isOk()).andReturn();
        long studentId = read(student).path("user_id").asLong();

        for (Route route : routes(studentId)) {
            assertError(mockMvc.perform(route.request()).andReturn(), 401, "UNAUTHENTICATED");
            for (var entry : sessions.entrySet()) {
                String loginName = entry.getKey();
                ApiTestSession login = entry.getValue();
                var request = route.request().session(login.session());
                if (route.writes()) {
                    request.header(ApiTestSession.CSRF_HEADER, login.token());
                }
                var result = mockMvc.perform(request).andReturn();
                if (route.allowed().contains(loginName)) {
                    assertThat(result.getResponse().getStatus())
                            .as("%s %s for %s", route.method(), route.path(), loginName)
                            .isEqualTo(route.allowedStatus());
                } else {
                    assertError(result, 403, "FORBIDDEN");
                }
            }
        }
    }

    @Test
    void csrfTokenIsSessionBoundAndLoginRotatesSessionAndToken() throws Exception {
        mockMvc.perform(get("/api/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));

        var anonymous = ApiTestSession.fetch(mockMvc, null);
        var anotherSession = ApiTestSession.fetch(mockMvc, null);
        assertThat(anonymous.token()).isNotBlank().isNotEqualTo(anotherSession.token());
        String initialId = anonymous.session().getId();
        assertError(mockMvc.perform(loginRequest(STUDENT)).andReturn(), 403, "CSRF_INVALID");
        assertError(mockMvc.perform(loginRequest(STUDENT).session(anonymous.session())
                .header(ApiTestSession.CSRF_HEADER, anotherSession.token())).andReturn(), 403, "CSRF_INVALID");
        mockMvc.perform(get(ME).session(anonymous.session())).andExpect(status().isUnauthorized());

        MvcResult result = mockMvc.perform(loginRequest(STUDENT).with(anonymous.write()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("student"))
                .andReturn();
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        String token = read(result).path("csrf_token").asText();
        assertThat(session.getId()).isNotEqualTo(initialId);
        assertThat(token).isNotBlank().isNotEqualTo(anonymous.token());
        assertThat(ApiTestSession.fetch(mockMvc, session).token()).isEqualTo(token);

        assertError(mockMvc.perform(post(LOGOUT).session(session)
                .header(ApiTestSession.CSRF_HEADER, anonymous.token())).andReturn(), 403, "CSRF_INVALID");
        mockMvc.perform(get(ME).session(session)).andExpect(status().isOk());
        mockMvc.perform(post(LOGOUT).session(session).header(ApiTestSession.CSRF_HEADER, token))
                .andExpect(status().isOk());
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void csrfIsRequiredForEachWriteMethodAndRejectionDoesNotReachBusinessValidation() throws Exception {
        var librarian = authenticate(LIBRARIAN);
        var sysadmin = authenticate(SYSADMIN);
        for (var write : Map.of(
                Route.write(HttpMethod.POST, "/api/books", LIBRARIAN), librarian,
                Route.write(HttpMethod.PUT, "/api/admin/clock", LIBRARIAN), librarian,
                Route.write(HttpMethod.PATCH, "/api/admin/accounts/1/status", SYSADMIN), sysadmin).entrySet()) {
            var route = write.getKey();
            var login = write.getValue();
            assertError(mockMvc.perform(route.request().session(login.session())).andReturn(), 403, "CSRF_INVALID");
            assertError(mockMvc.perform(route.request().with(login.write())).andReturn(), 400, "INVALID_PAYLOAD");
        }
    }

    @Test
    void errorsShareTheDesignedEnvelopeAndCorrelateHeaderAndBusinessRequestIds() throws Exception {
        UUID headerId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        var student = authenticate(STUDENT);
        var librarian = authenticate(LIBRARIAN);

        MvcResult invalid = mockMvc.perform(get("/api/books").session(student.session())
                .param("page", "invalid").header(REQUEST_ID_HEADER, headerId)).andReturn();
        assertThat(assertError(invalid, 400, "INVALID_ARGUMENT")).isEqualTo(headerId.toString());

        var businessError = mockMvc.perform(post("/api/circulation/checkin").with(librarian.write())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(Map.of("loanId", 999999L, "requestId", businessId))))
                .andReturn();
        assertThat(assertError(businessError, 404, "LOAN_NOT_FOUND")).isEqualTo(businessId.toString());

        var invalidBody = mockMvc.perform(post("/api/circulation/checkin").with(librarian.write())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(Map.of("loanId", 0L, "requestId", businessId))))
                .andReturn();
        assertThat(assertError(invalidBody, 400, "INVALID_ARGUMENT")).isEqualTo(businessId.toString());

        var unknownRoute = mockMvc.perform(get("/api/unknown-week3-route")).andReturn();
        assertThat(UUID.fromString(assertError(unknownRoute, 404, "NOT_FOUND"))).isNotNull();
        var wrongMethod = mockMvc.perform(post("/api/analysis/ranking").with(librarian.write())).andReturn();
        assertError(wrongMethod, 405, "METHOD_NOT_ALLOWED");
        assertThat(wrongMethod.getResponse().getHeader("Allow")).contains("GET");
        var wrongContentType = mockMvc.perform(post("/api/books").with(librarian.write())
                .contentType(MediaType.TEXT_PLAIN).content("text")).andReturn();
        assertError(wrongContentType, 415, "UNSUPPORTED_MEDIA_TYPE");
        var unavailableFormat = mockMvc.perform(get("/api/books").session(student.session())
                .accept(MediaType.IMAGE_PNG)).andReturn();
        assertError(unavailableFormat, 406, "NOT_ACCEPTABLE");
    }

    @Test
    void unexpectedErrorsReturnTheEnvelopeWithoutInternalDetails() throws Exception {
        var fixture = standaloneSetup(new FailingEndpoint())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        var result = fixture.perform(get("/api/test-failing-endpoint")).andReturn();
        assertError(result, 500, "INTERNAL_ERROR");
        assertThat(result.getResponse().getContentAsString()).doesNotContain(FailingEndpoint.INTERNAL_DETAIL);
    }

    private static List<Route> routes(long studentId) {
        return List.of(
                Route.read(ME, STUDENT, LIBRARIAN, BUYER, SYSADMIN),
                Route.read("/api/books", STUDENT, LIBRARIAN),
                Route.write(HttpMethod.POST, "/api/books", LIBRARIAN),
                Route.write(HttpMethod.POST, "/api/circulation/checkout", STUDENT, LIBRARIAN),
                Route.write(HttpMethod.POST, "/api/circulation/checkin", STUDENT, LIBRARIAN),
                Route.write(HttpMethod.POST, "/api/circulation/reservations", STUDENT),
                Route.read("/api/circulation/students", LIBRARIAN),
                Route.read("/api/circulation/loans?studentId=" + studentId, STUDENT, LIBRARIAN),
                Route.read("/api/circulation/reservations?studentId=" + studentId, STUDENT, LIBRARIAN),
                Route.read("/api/admin/clock", LIBRARIAN),
                Route.write(HttpMethod.PUT, "/api/admin/clock", LIBRARIAN),
                Route.read("/api/analysis/ranking", LIBRARIAN),
                Route.read("/api/analysis/major-recommendation", STUDENT),
                Route.read("/api/purchase/suggestions", BUYER),
                Route.read("/api/recommendations/similar", STUDENT),
                new Route(HttpMethod.GET, "/api/recommendations/similar/" + UUID.randomUUID() + "/export",
                        Set.of(STUDENT), 404),
                Route.read("/api/admin/accounts", SYSADMIN),
                Route.write(HttpMethod.POST, "/api/admin/accounts", SYSADMIN),
                Route.write(HttpMethod.PUT, "/api/admin/accounts/1", SYSADMIN),
                Route.write(HttpMethod.PATCH, "/api/admin/accounts/1/status", SYSADMIN),
                Route.read("/api/admin/majors", SYSADMIN),
                Route.write(HttpMethod.POST, "/api/admin/majors", SYSADMIN),
                Route.write(HttpMethod.PUT, "/api/admin/majors/1", SYSADMIN)
        );
    }

    private ApiTestSession authenticate(String name) throws Exception {
        var anonymous = ApiTestSession.fetch(mockMvc, null);
        var result = mockMvc.perform(loginRequest(name).with(anonymous.write()))
                .andExpect(status().isOk()).andReturn();
        return ApiTestSession.fetch(mockMvc, (MockHttpSession) result.getRequest().getSession(false));
    }

    private MockHttpServletRequestBuilder loginRequest(String name) throws Exception {
        return post(LOGIN).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(Map.of("loginName", name, "password", "CampusLib#2026")));
    }

    private String assertError(MvcResult result, int statusCode, String errorCode) throws Exception {
        var request = result.getRequest();
        assertThat(result.getResponse().getStatus())
                .as("%s %s", request.getMethod(), request.getRequestURI())
                .isEqualTo(statusCode);
        assertThat(result.getResponse().getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        JsonNode error = read(result);
        assertThat(error.fieldNames()).toIterable().containsExactlyInAnyOrder("error_code", "message", "request_id");
        assertThat(error.path("error_code").isTextual()).isTrue();
        assertThat(error.path("message").isTextual()).isTrue();
        assertThat(error.path("request_id").isTextual()).isTrue();
        assertThat(error.path("error_code").asText()).isNotBlank();
        assertThat(error.path("message").asText()).isNotBlank();
        assertThat(error.path("error_code").asText()).isEqualTo(errorCode);
        String requestId = error.path("request_id").asText();
        assertThat(requestId).isNotBlank();
        assertThat(result.getResponse().getHeader(REQUEST_ID_HEADER)).isEqualTo(requestId);
        return requestId;
    }

    private JsonNode read(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsByteArray());
    }

    @RestController
    private static class FailingEndpoint {
        private static final String INTERNAL_DETAIL = "internal test detail";

        @GetMapping("/api/test-failing-endpoint")
        public void fail() {
            throw new IllegalStateException(INTERNAL_DETAIL);
        }
    }

    private record Route(HttpMethod method, String path, Set<String> allowed, int allowedStatus) {
        private static Route read(String path, String... allowed) {
            return new Route(HttpMethod.GET, path, Set.of(allowed), 200);
        }

        private static Route write(HttpMethod method, String path, String... allowed) {
            return new Route(method, path, Set.of(allowed), 400);
        }

        private boolean writes() {
            return !HttpMethod.GET.equals(method);
        }

        private MockHttpServletRequestBuilder request() {
            var request = MockMvcRequestBuilders.request(method, path);
            if (writes()) {
                // This body fails validation only after authorization and CSRF checks pass.
                request.contentType(MediaType.APPLICATION_JSON).content("{");
            }
            return request;
        }
    }
}
