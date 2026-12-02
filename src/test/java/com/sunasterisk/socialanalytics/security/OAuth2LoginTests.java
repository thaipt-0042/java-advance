package com.sunasterisk.socialanalytics.security;

import static com.sunasterisk.socialanalytics.support.TestEntities.persisted;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sunasterisk.socialanalytics.dto.LatestRunResponse;
import com.sunasterisk.socialanalytics.entity.SocialPlatform;
import com.sunasterisk.socialanalytics.entity.User;
import com.sunasterisk.socialanalytics.entity.UserRole;
import com.sunasterisk.socialanalytics.service.ExchangeRateService;
import com.sunasterisk.socialanalytics.service.PostService;
import com.sunasterisk.socialanalytics.service.UserAccountService;
import com.sunasterisk.socialanalytics.service.metrics.MetricUpdateService;
import com.sunasterisk.socialanalytics.support.FixedClockConfiguration;
import com.sunasterisk.socialanalytics.web.DashboardController;
import com.sunasterisk.socialanalytics.web.LoginController;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.web.WebAttributes;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.util.SerializationUtils;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Login with Facebook / X configured (fake client ids): the redirects to the providers, a failed callback, and the
 * pages as a logged-in Facebook / X user. The providers themselves are never called.
 */
@WebMvcTest(controllers = {LoginController.class, DashboardController.class}, properties = {
    "app.oauth2.facebook.client-id=fb-id",
    "app.oauth2.facebook.client-secret=fb-secret",
    "app.oauth2.twitter.client-id=x-id",
    "app.oauth2.twitter.client-secret=x-secret",
    "app.oauth2.token-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "app.oauth2.admin-accounts=TWITTER:44196397",
    "app.demo-login.enabled=false",
})
@Import({SecurityConfig.class, FixedClockConfiguration.class})
class OAuth2LoginTests {

    private static final String ADMIN_ID = "44196397";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MetricUpdateService metricUpdateService;

    @MockitoBean
    private PostService postService;

    /** Unstubbed, it answers "no rate": the ad-cost block then shows its note. */
    @MockitoBean
    private ExchangeRateService exchangeRateService;

    @BeforeEach
    void noAdCost() {
        when(postService.totalAdCost()).thenReturn(BigDecimal.ZERO);
    }

    @MockitoBean
    private UserAccountService userAccountService;

    @MockitoBean
    private JdbcTemplate jdbcTemplate;

    @Test
    void theLoginPageOffersBothProvidersAndNoDemoForm() throws Exception {
        mockMvc.perform(get("/login"))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("href=\"/oauth2/authorization/facebook\""),
                        containsString("href=\"/oauth2/authorization/twitter\""),
                        containsString("Đăng nhập bằng X"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("Tài khoản demo"))));
    }

    @Test
    void xUsesPkceWithS256() throws Exception {
        String location = mockMvc.perform(get("/oauth2/authorization/twitter"))
                .andExpect(status().isFound())
                .andReturn().getResponse().getRedirectedUrl();

        UriComponents uri = UriComponentsBuilder.fromUri(URI.create(location)).build();
        assertThat(uri.getHost()).isEqualTo("x.com");
        assertThat(uri.getPath()).isEqualTo("/i/oauth2/authorize");
        assertThat(uri.getQueryParams().getFirst("client_id")).isEqualTo("x-id");
        assertThat(uri.getQueryParams().getFirst("code_challenge")).isNotBlank();
        assertThat(uri.getQueryParams().getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(uri.getQueryParams().getFirst("state")).isNotBlank();
        assertThat(uri.getQueryParams().getFirst("scope")).isEqualTo("users.read%20tweet.read");
        assertThat(uri.getQueryParams().getFirst("redirect_uri"))
                .isEqualTo("http://localhost/login/oauth2/code/twitter");
    }

    @Test
    void facebookUsesTheConfiguredGraphVersion() throws Exception {
        String location = mockMvc.perform(get("/oauth2/authorization/facebook"))
                .andExpect(status().isFound())
                .andReturn().getResponse().getRedirectedUrl();

        UriComponents uri = UriComponentsBuilder.fromUri(URI.create(location)).build();
        assertThat(uri.getHost()).isEqualTo("www.facebook.com");
        assertThat(uri.getPath()).isEqualTo("/v27.0/dialog/oauth");
        // Spring Security 7 adds PKCE to every client by default (ClientSettings.requireProofKey).
        assertThat(uri.getQueryParams().getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(uri.getQueryParams().getFirst("scope")).isEqualTo("public_profile%20email");
    }

    @Test
    void aRefusedOrForgedCallbackGoesBackToTheLoginPageWithAMessage() throws Exception {
        mockMvc.perform(get("/login/oauth2/code/twitter").param("error", "access_denied").param("state", "forged"))
                .andExpect(redirectedUrl("/login?error"));
        mockMvc.perform(get("/login/oauth2/code/facebook").param("code", "c").param("state", "unknown"))
                .andExpect(redirectedUrl("/login?error"));
        mockMvc.perform(get("/login").param("error", ""))
                .andExpect(content().string(containsString("Đăng nhập không thành công")));
    }

    @Test
    void cancellingAtXLeavesNoClientSecretInTheSession() throws Exception {
        MvcResult authorization = mockMvc.perform(get("/oauth2/authorization/twitter")).andReturn();
        MockHttpSession session = (MockHttpSession) authorization.getRequest().getSession(false);
        String state = UriComponentsBuilder.fromUriString(authorization.getResponse().getRedirectedUrl()).build()
                .getQueryParams().getFirst("state");
        state = URLDecoder.decode(state, StandardCharsets.UTF_8);

        mockMvc.perform(get("/login/oauth2/code/twitter").session(session)
                        .param("error", "access_denied").param("state", state))
                .andExpect(redirectedUrl("/login?error"));

        assertThat(Collections.list(session.getAttributeNames())).allSatisfy(name ->
                assertThat(new String(SerializationUtils.serialize(session.getAttribute(name)),
                        StandardCharsets.ISO_8859_1)).doesNotContain("x-secret"));
        assertThat(session.getAttribute(WebAttributes.AUTHENTICATION_EXCEPTION)).isNull();
    }

    @Test
    void anAdminLoggedInWithXSeesItsNameAndRunsTheJobAsItself() throws Exception {
        when(metricUpdateService.latest()).thenReturn(LatestRunResponse.of(null, null));
        when(metricUpdateService.startManual(any())).thenReturn(3L);
        SocialUser admin = socialUser(ADMIN_ID, UserRole.ADMIN);

        mockMvc.perform(get("/dashboard").with(oauth2Login().oauth2User(admin)))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("Sun* Việt Nam"), containsString("Chạy job ngay"))));
        mockMvc.perform(post("/dashboard/update-metrics").with(oauth2Login().oauth2User(admin)).with(csrf()))
                .andExpect(redirectedUrl("/dashboard"));

        verify(metricUpdateService).startManual(5L);
    }

    @Test
    void aUserLoggedInWithFacebookCannotRunTheJob() throws Exception {
        mockMvc.perform(post("/dashboard/update-metrics").with(oauth2Login().oauth2User(socialUser("2001",
                        UserRole.USER))).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void anAdminRemovedFromTheListIsLoggedOutAtItsNextRequest() throws Exception {
        // Logged in as ADMIN before APP_ADMIN_ACCOUNTS lost it; the session (in MySQL) outlived the restart.
        SocialUser formerAdmin = socialUser("2002", UserRole.ADMIN);

        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(get("/dashboard").session(session).with(oauth2Login().oauth2User(formerAdmin)))
                .andExpect(redirectedUrl("/login"));
        assertThat(session.isInvalid()).isTrue();
        mockMvc.perform(post("/dashboard/update-metrics").with(oauth2Login().oauth2User(formerAdmin)).with(csrf()))
                .andExpect(redirectedUrl("/login"));
        mockMvc.perform(get("/api/v1/posts").with(oauth2Login().oauth2User(formerAdmin)))
                .andExpect(status().isUnauthorized());
        verify(metricUpdateService, never()).startManual(any());
    }

    @Test
    void aUserAddedToTheListLogsInAgainToGetAdmin() throws Exception {
        mockMvc.perform(get("/dashboard").with(oauth2Login().oauth2User(socialUser(ADMIN_ID, UserRole.USER))))
                .andExpect(redirectedUrl("/login"));
    }

    private static SocialUser socialUser(String providerUserId, UserRole role) {
        User user = new User(SocialPlatform.TWITTER, providerUserId, "Sun* Việt Nam");
        user.setRole(role);
        return new SocialUser(persisted(user, 5L, Instant.EPOCH, Instant.EPOCH));
    }
}
