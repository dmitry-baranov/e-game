package ru.itis.diploma.security.config;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.rememberme.CookieTheftException;
import org.springframework.security.web.authentication.rememberme.PersistentRememberMeToken;
import org.springframework.security.web.authentication.rememberme.PersistentTokenBasedRememberMeServices;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationFilter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RememberMeFailureFilterTest {
    private final RememberMeFailureFilter filter = new RememberMeFailureFilter();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsMismatchedTokenAndRedirectsToLogin() throws Exception {
        var request = new MockHttpServletRequest("GET", "/lab/admin/bot-experiments/5");
        request.setContextPath("/lab");
        var response = new MockHttpServletResponse();
        SecurityContextHolder.getContext().setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated("user", null, java.util.List.of()));

        filter.doFilter(request, response, (req, res) -> {
            throw new CookieTheftException("token mismatch");
        });

        assertEquals(302, response.getStatus());
        assertEquals("/lab/sign-in?rememberMeExpired", response.getRedirectedUrl());
        var cookie = response.getCookie("remember-me");
        assertNotNull(cookie);
        assertEquals(0, cookie.getMaxAge());
        assertEquals("/lab", cookie.getPath());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void passesNormalRequestsThrough() throws Exception {
        var chain = new MockFilterChain();
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(), response, chain);
        assertNotNull(chain.getRequest());
        assertEquals(200, response.getStatus());
    }

    @Test
    void doesNotHideOtherFailures() {
        assertThrows(ServletException.class, () -> filter.doFilter(
            new MockHttpServletRequest(), new MockHttpServletResponse(),
            (req, res) -> { throw new ServletException("other failure"); }));
    }

    @Test
    void actualRememberMeMismatchRevokesTokensWithoutAuthenticating() throws Exception {
        var repository = mock(PersistentTokenRepository.class);
        when(repository.getTokenForSeries("series")).thenReturn(
            new PersistentRememberMeToken("user", "series", "valid-token", new java.util.Date()));
        var service = new PersistentTokenBasedRememberMeServices(
            "test-key", mock(UserDetailsService.class), repository);
        var rememberFilter = new RememberMeAuthenticationFilter(mock(AuthenticationManager.class), service);
        var request = new MockHttpServletRequest("GET", "/admin/bot-experiments/5");
        request.setCookies(new jakarta.servlet.http.Cookie("remember-me",
            java.util.Base64.getEncoder().encodeToString("series:wrong-token".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) ->
            rememberFilter.doFilter(req, res, new MockFilterChain()));

        verify(repository).removeUserTokens("user");
        assertEquals("/sign-in?rememberMeExpired", response.getRedirectedUrl());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
}
