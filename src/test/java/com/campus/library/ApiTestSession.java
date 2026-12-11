package com.campus.library;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

record ApiTestSession(MockHttpSession session, String token) {
    static final String CSRF_HEADER = "X-CSRF-Token";

    static RequestPostProcessor csrf(MockMvc mockMvc, MockHttpSession session) throws Exception {
        return fetch(mockMvc, session).write();
    }

    static ApiTestSession fetch(MockMvc mockMvc, MockHttpSession session) throws Exception {
        var request = get("/api/auth/csrf");
        if (session != null) {
            request.session(session);
        }
        var result = mockMvc.perform(request).andExpect(status().isOk()).andReturn();
        String token = JsonPath.read(result.getResponse().getContentAsString(), "$.csrf_token");
        return new ApiTestSession((MockHttpSession) result.getRequest().getSession(false), token);
    }

    RequestPostProcessor write() {
        return request -> {
            request.setSession(session);
            request.addHeader(CSRF_HEADER, token);
            return request;
        };
    }
}
