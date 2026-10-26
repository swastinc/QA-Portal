package com.nathcorp.QAPortal.config;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;

import java.time.Duration;

/** A non-credential marker for the next interactive Entra authorization request. */
public final class LoginPromptCookie {
    private static final String NAME = "QA_LOGIN_PROMPT";

    private LoginPromptCookie() {}

    public static String prompt(HttpServletRequest request) {
        String reason = request.getParameter("reason");
        if ("manual_logout".equals(reason)) return "select_account";
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (NAME.equals(cookie.getName()) && "select_account".equals(cookie.getValue())) {
                    return "select_account";
                }
            }
            for (Cookie cookie : request.getCookies()) {
                if (NAME.equals(cookie.getName()) && "login".equals(cookie.getValue())) {
                    return "login";
                }
            }
        }
        if ("session_expired".equals(reason)) return "login";
        return null;
    }

    public static void set(HttpServletResponse response, String prompt, boolean secure) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(NAME, prompt)
                .httpOnly(true).secure(secure).sameSite("Strict").path("/")
                .maxAge(Duration.ofDays(30)).build().toString());
    }

    public static void clear(HttpServletResponse response, boolean secure) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(NAME, "")
                .httpOnly(true).secure(secure).sameSite("Strict").path("/")
                .maxAge(Duration.ZERO).build().toString());
    }

    public static void clearSessionCookie(HttpServletResponse response, boolean secure) {
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from("QA_SESSION", "")
                .httpOnly(true).secure(secure).sameSite("Strict").path("/")
                .maxAge(Duration.ZERO).build().toString());
    }

    public static void markExpiredSession(HttpServletRequest request, HttpServletResponse response,
            boolean secure) {
        if (request.getRequestedSessionId() != null && !request.isRequestedSessionIdValid()) {
            if (!"select_account".equals(prompt(request))) set(response, "login", secure);
            clearSessionCookie(response, secure);
        }
    }
}
