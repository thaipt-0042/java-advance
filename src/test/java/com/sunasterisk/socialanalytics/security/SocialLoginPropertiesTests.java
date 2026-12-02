package com.sunasterisk.socialanalytics.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import com.sunasterisk.socialanalytics.entity.SocialPlatform;
import com.sunasterisk.socialanalytics.security.SocialLoginProperties.AdminAccount;
import com.sunasterisk.socialanalytics.security.SocialLoginProperties.Provider;
import org.junit.jupiter.api.Test;

class SocialLoginPropertiesTests {


    private static final Provider OFF = new Provider(null, null);
    private static final Provider ON = new Provider("id", "secret");

    @Test
    void noProviderNeedsNoKey() {
        SocialLoginProperties properties = properties(OFF, new Provider("", ""), null, null);

        assertThat(properties.enabledPlatforms()).isEmpty();
        assertThat(properties.admins()).isEmpty();
    }

    @Test
    void aProviderNeedsBothValuesAndTheKey() {
        assertThatThrownBy(() -> properties(new Provider("id", null), OFF, null, null))
                .hasMessage("app.oauth2.facebook: set both client-id and client-secret, or neither");
        assertThatThrownBy(() -> properties(OFF, ON, " ", null))
                .hasMessageStartingWith("OAuth2 login is configured: set app.oauth2.token-encryption-key");
        assertThatThrownBy(() -> properties(OFF, ON, "c2hvcnQ=", null))
                .hasMessage("Token encryption key must be 32 bytes (got 5)");

        SocialLoginProperties properties = properties(ON, ON, TokenCipherTests.KEY, null);
        assertThat(properties.enabledPlatforms()).containsExactly(SocialPlatform.FACEBOOK, SocialPlatform.TWITTER);
    }

    @Test
    void adminAccountsArePlatformColonId() {
        SocialLoginProperties properties = properties(OFF, OFF, null,
                " FACEBOOK:123 , twitter:44196397,, ");

        assertThat(properties.admins()).containsExactlyInAnyOrder(new AdminAccount(SocialPlatform.FACEBOOK, "123"),
                new AdminAccount(SocialPlatform.TWITTER, "44196397"));
        assertThatThrownBy(() -> properties(OFF, OFF, null, "FACEBOOK123"))
                .hasMessageContaining("\"FACEBOOK123\" is not PLATFORM:id");
        assertThatThrownBy(() -> properties(OFF, OFF, null, "INSTAGRAM:1"))
                .hasMessageContaining("\"INSTAGRAM:1\"");
        assertThatThrownBy(() -> properties(OFF, OFF, null, "TWITTER: "))
                .hasMessageContaining("is not PLATFORM:id");
    }

    private static SocialLoginProperties properties(Provider facebook, Provider twitter, String key, String admins) {
        return new SocialLoginProperties(facebook, twitter, "v27.0", key, admins, Duration.ofSeconds(3),
                Duration.ofSeconds(5));
    }
}
