package com.sunasterisk.socialanalytics.security;

import static com.sunasterisk.socialanalytics.support.TestEntities.persisted;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

import com.sunasterisk.socialanalytics.entity.SocialPlatform;
import com.sunasterisk.socialanalytics.entity.User;
import com.sunasterisk.socialanalytics.entity.UserRole;
import com.sunasterisk.socialanalytics.service.ExchangeRateService;
import com.sunasterisk.socialanalytics.service.PostService;
import com.sunasterisk.socialanalytics.service.UserAccountService;
import com.sunasterisk.socialanalytics.service.UserAccountService.SocialProfile;
import com.sunasterisk.socialanalytics.service.metrics.MetricUpdateService;
import com.sunasterisk.socialanalytics.support.FixedClockConfiguration;
import com.sunasterisk.socialanalytics.web.DashboardController;
import com.sunasterisk.socialanalytics.web.LoginController;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The whole X login through the real filter chain: redirect to X, then the callback, with X answered by
 * {@link MockRestServiceServer} behind the {@code socialLoginHttp} request factory. So the token client, the user
 * info client with its converter, the user service and the token store configured in {@link SecurityConfig} are
 * all on the path.
 */
@WebMvcTest(controllers = {LoginController.class, DashboardController.class}, properties = {
    "app.oauth2.twitter.client-id=x-id",
    "app.oauth2.twitter.client-secret=x-secret",
    "app.oauth2.token-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
    "app.oauth2.admin-accounts=TWITTER:44196397",
    "app.demo-login.enabled=false",
})
@Import({SecurityConfig.class, FixedClockConfiguration.class})
class OAuth2CallbackTests {

    private static final RestTemplate X_CLIENT = new RestTemplate();
    private static final MockRestServiceServer X = MockRestServiceServer.bindTo(X_CLIENT).build();

    @TestBean(name = SecurityConfig.SOCIAL_LOGIN_HTTP)
    private ClientHttpRequestFactory socialLoginHttp;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MetricUpdateService metricUpdateService;

    @MockitoBean
    private PostService postService;

    @MockitoBean
    private ExchangeRateService exchangeRateService;

    @MockitoBean
    private UserAccountService userAccountService;

    @MockitoBean
    private JdbcTemplate jdbcTemplate;

    static ClientHttpRequestFactory socialLoginHttp() {
        return X_CLIENT.getRequestFactory();
    }

    @AfterEach
    void resetX() {
        X.reset();
    }

    @Test
    void anAdminLogsInWithX() throws Exception {
        X.expect(requestTo("https://api.x.com/2/oauth2/token")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", startsWith("Basic ")))
                .andRespond(withSuccess("""
                        {"access_token": "x-access-token", "token_type": "bearer", "expires_in": 7200,
                         "scope": "users.read tweet.read"}
                        """, MediaType.APPLICATION_JSON));
        X.expect(requestTo("https://api.x.com/2/users/me?user.fields=profile_image_url"))
                .andExpect(header("Authorization", "Bearer x-access-token"))
                .andRespond(withSuccess("""
                        {"data": {"id": "44196397", "name": "Sun* Việt Nam", "username": "sun_asterisk",
                                  "profile_image_url": "https://pbs.twimg.com/a.jpg"}}
                        """, MediaType.APPLICATION_JSON));
        when(userAccountService.sync(any(), any())).thenAnswer(invocation -> {
            SocialProfile profile = invocation.getArgument(0);
            User user = new User(profile.provider(), profile.providerUserId(), profile.displayName());
            user.setRole(invocation.getArgument(1));
            return persisted(user, 5L, Instant.EPOCH, Instant.EPOCH);
        });

        MockHttpSession session = new MockHttpSession();
        MvcResult callback = mockMvc.perform(get("/login/oauth2/code/twitter").session(session)
                        .param("code", "the-code").param("state", startLogin(session)))
                .andExpect(redirectedUrl("/dashboard"))
                .andReturn();

        X.verify();
        // X's data wrapper removed by the user info client's converter, the role from the admin list.
        verify(userAccountService).sync(new SocialProfile(SocialPlatform.TWITTER, "44196397", "Sun* Việt Nam", null,
                "https://pbs.twimg.com/a.jpg"), UserRole.ADMIN);
        // The token goes to the JDBC store (encrypted there, EncryptedTokensTests), not to memory.
        verify(jdbcTemplate).update(contains("INSERT INTO oauth2_authorized_client"),
                any(PreparedStatementSetter.class));
        SecurityContext context = (SecurityContext) callback.getRequest().getSession()
                .getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        assertThat(context.getAuthentication().getPrincipal()).isInstanceOf(SocialUser.class)
                .hasToString("SocialUser[TWITTER:44196397, ADMIN]");
    }

    @Test
    void xHangingEndsTheLoginOnTheLoginPage() throws Exception {
        X.expect(requestTo("https://api.x.com/2/oauth2/token"))
                .andRespond(withException(new SocketTimeoutException("Read timed out")));

        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(get("/login/oauth2/code/twitter").session(session)
                        .param("code", "the-code").param("state", startLogin(session)))
                .andExpect(redirectedUrl("/login?error"));

        X.verify();
        verify(userAccountService, never()).sync(any(), any());
    }

    /** Clicks "Đăng nhập bằng X": the authorization request is kept in the session; returns its state. */
    private String startLogin(MockHttpSession session) throws Exception {
        String location = mockMvc.perform(get("/oauth2/authorization/twitter").session(session))
                .andReturn().getResponse().getRedirectedUrl();
        String state = UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("state");
        return URLDecoder.decode(state, StandardCharsets.UTF_8);
    }
}
