package com.nathcorp.QAPortal.config;

import com.nathcorp.QAPortal.ex.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class FrontendRoutesTests {
    private MockMvc routes(boolean packaged, String origin) {
        return MockMvcBuilders.standaloneSetup(new FrontendRoutes(origin, packaged
                ? new ByteArrayResource(new byte[0]) : new ClassPathResource("absent-frontend-index.html")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void packagedFrontendServesReactRoutes() throws Exception {
        for (String route : new String[] {"/", "/login", "/home", "/auth/callback"}) {
            routes(true, "https://portal.example").perform(get(route))
                    .andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
        }
    }

    @Test void ideBackendRedirectsToViteAndPreservesLoginReason() throws Exception {
        routes(false, "http://localhost:5173").perform(get("http://localhost:8080/login?reason=sign_in_failed"))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("http://localhost:5173/login?reason=sign_in_failed"));
    }

    @Test void missingBuildAtPublicOriginDoesNotCauseRedirectLoop() throws Exception {
        routes(false, "http://localhost:8080").perform(get("http://localhost:8080/home"))
                .andExpect(status().isServiceUnavailable()).andExpect(forwardedUrl(null));
    }

    @Test void doesNotForwardUnknownApiRoutesToReact() throws Exception {
        routes(false, "http://localhost:5173").perform(get("/api/missing"))
                .andExpect(status().isNotFound()).andExpect(forwardedUrl(null));
    }
}
