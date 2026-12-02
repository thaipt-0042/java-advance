package com.sunasterisk.socialanalytics.security;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;

/** The two calls to a provider during a login give up after the configured timeouts. */
class SocialClientRegistrationsTests {

    private static final Duration TIMEOUT = Duration.ofMillis(300);

    /** Accepts connections (the kernel's backlog) and never answers: a provider that hangs. */
    private ServerSocket hangingProvider;
    private ClientRegistration registration;
    private ClientHttpRequestFactory requestFactory;

    @BeforeEach
    void startHangingProvider() throws IOException {
        hangingProvider = new ServerSocket(0);
        String baseUrl = "http://localhost:" + hangingProvider.getLocalPort();
        SocialLoginProperties properties = new SocialLoginProperties(new SocialLoginProperties.Provider(null, null),
                new SocialLoginProperties.Provider("x-id", "x-secret"), "v27.0", TokenCipherTests.KEY, null,
                TIMEOUT, TIMEOUT);
        registration = ClientRegistration.withClientRegistration(SocialClientRegistrations.of(properties).getFirst())
                .tokenUri(baseUrl + "/2/oauth2/token")
                .userInfoUri(baseUrl + "/2/users/me")
                .build();
        requestFactory = SocialClientRegistrations.requestFactory(properties);
    }

    @AfterEach
    void stopHangingProvider() throws IOException {
        hangingProvider.close();
    }

    @Test
    void theTokenExchangeGivesUpAfterTheReadTimeout() {
        OAuth2AuthorizationCodeGrantRequest grant = new OAuth2AuthorizationCodeGrantRequest(registration,
                new OAuth2AuthorizationExchange(OAuth2AuthorizationRequest.authorizationCode()
                        .authorizationUri(registration.getProviderDetails().getAuthorizationUri())
                        .clientId("x-id").redirectUri("http://localhost/login/oauth2/code/twitter").state("s")
                        .build(),
                        OAuth2AuthorizationResponse.success("code")
                                .redirectUri("http://localhost/login/oauth2/code/twitter").state("s").build()));

        assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                assertThatThrownBy(() -> SocialClientRegistrations.tokenClient(requestFactory).getTokenResponse(grant))
                        .isInstanceOf(OAuth2AuthorizationException.class)
                        .hasRootCauseInstanceOf(SocketTimeoutException.class));
    }

    @Test
    void readingTheAccountGivesUpAfterTheReadTimeout() {
        OAuth2UserRequest request = new OAuth2UserRequest(registration, new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER, "token", Instant.now(), Instant.now().plusSeconds(60)));

        assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                assertThatThrownBy(() -> SocialClientRegistrations.userInfoClient(requestFactory).loadUser(request))
                        .isInstanceOf(OAuth2AuthenticationException.class)
                        .hasRootCauseInstanceOf(SocketTimeoutException.class));
    }
}
