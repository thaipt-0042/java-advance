package com.sunasterisk.socialanalytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.sunasterisk.socialanalytics.entity.SocialPlatform;
import com.sunasterisk.socialanalytics.entity.User;
import com.sunasterisk.socialanalytics.entity.UserRole;
import com.sunasterisk.socialanalytics.repository.UserRepository;
import com.sunasterisk.socialanalytics.service.UserAccountService.SocialProfile;
import com.sunasterisk.socialanalytics.support.TestcontainersConfiguration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The retry of {@link UserAccountService#sync} against MySQL's real UNIQUE {@code uk_users_provider_user}. Not
 * {@code @Transactional}: the retry must run in a new transaction, as in production. The race (two first logins of
 * one account, both finding no row) is reproduced by letting the lookup miss the row once.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class UserAccountConcurrentLoginTests {

    @Autowired
    private UserAccountService service;

    @MockitoSpyBean
    private UserRepository userRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void aFirstLoginThatLostTheRaceUpdatesTheRowTheOtherCreated() {
        String providerUserId = "race-" + UUID.randomUUID();
        User created = service.sync(new SocialProfile(SocialPlatform.TWITTER, providerUserId, "First login", null,
                null), UserRole.USER);
        // Then the spy's own answer: the real repository.
        Answer<?> real = mockingDetails(userRepository).getMockCreationSettings().getDefaultAnswer();
        doReturn(Optional.empty()).doAnswer(real).when(userRepository)
                .findByProviderAndProviderUserId(SocialPlatform.TWITTER, providerUserId);

        User user = service.sync(new SocialProfile(SocialPlatform.TWITTER, providerUserId, "Second login",
                "a@example.com", null), UserRole.ADMIN);

        assertThat(user.getId()).isEqualTo(created.getId());
        verify(userRepository, times(3)).saveAndFlush(any());
        assertThat(jdbcTemplate.queryForList("select id, display_name, email, role from users "
                + "where provider = 'TWITTER' and provider_user_id = ?", providerUserId))
                .containsExactly(Map.of("id", created.getId(), "display_name", "Second login",
                        "email", "a@example.com", "role", "ADMIN"));
    }
}
