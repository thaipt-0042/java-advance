package com.sunasterisk.socialanalytics.web;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sunasterisk.socialanalytics.dto.LatestRunResponse;
import com.sunasterisk.socialanalytics.entity.RunStatus;
import com.sunasterisk.socialanalytics.entity.RunTrigger;
import com.sunasterisk.socialanalytics.exception.ConflictException;
import com.sunasterisk.socialanalytics.security.SecurityConfig;
import com.sunasterisk.socialanalytics.service.ExchangeRateService.ExchangeRate;
import com.sunasterisk.socialanalytics.service.ExchangeRateService;
import com.sunasterisk.socialanalytics.service.PostService;
import com.sunasterisk.socialanalytics.service.metrics.MetricUpdateService;
import com.sunasterisk.socialanalytics.support.FixedClockConfiguration;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** The dashboard page with the real security rules and templates; the job service is mocked. */
@WebMvcTest(controllers = DashboardController.class, properties = {
    "app.demo-login.enabled=true",
    "app.demo-login.admin-password=test-admin-password",
    "app.demo-login.user-password=test-user-password",
})
@Import({SecurityConfig.class, FixedClockConfiguration.class})
class DashboardControllerTests {

    private static final LatestRunResponse PARTIAL_RUN = new LatestRunResponse(12L, RunStatus.PARTIAL,
            RunTrigger.SCHEDULED, Instant.parse("2026-11-20T03:00:00Z"), Instant.parse("2026-11-20T03:00:05Z"), 3, 1,
            4, "1/3 tài khoản lỗi: TWITTER/page (timeout)", Instant.parse("2026-11-20T03:00:05Z"));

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

    @Test
    void showsTheLastUpdateAndTheLatestRunInVietnamTime() throws Exception {
        when(metricUpdateService.latest()).thenReturn(PARTIAL_RUN);

        mockMvc.perform(get("/dashboard").with(user("viewer").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        // 03:00:05 UTC is 10:00:05 in Asia/Ho_Chi_Minh
                        containsString("<strong>20/11/2026 10:00:05</strong>"),
                        containsString("(giờ Asia/Ho_Chi_Minh)"),
                        containsString("#12"),
                        containsString("Thành công một phần"),
                        containsString("theo lịch"),
                        containsString("3 tài khoản, 1 lỗi, 4 snapshot"),
                        containsString("1/3 tài khoản lỗi: TWITTER/page (timeout)"),
                        containsString("viewer"))));
    }

    @Test
    void beforeTheFirstRun() throws Exception {
        when(metricUpdateService.latest()).thenReturn(LatestRunResponse.of(null, null));

        mockMvc.perform(get("/dashboard").with(user("viewer").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("Chưa có lần cập nhật nào"),
                        containsString("Job chưa chạy lần nào"))));
    }

    @Test
    void showsTheAdCostInUsdAndVndWithTodaysRate() throws Exception {
        when(metricUpdateService.latest()).thenReturn(PARTIAL_RUN);
        when(postService.totalAdCost()).thenReturn(new BigDecimal("1234.50"));
        when(exchangeRateService.usdToVndToday()).thenReturn(Optional.of(
                new ExchangeRate("USD", "VND", LocalDate.of(2026, 11, 20), new BigDecimal("25100"))));

        mockMvc.perform(get("/dashboard").with(user("viewer").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("1 USD = 25.100 VND (ngày 2026-11-20)"),
                        containsString("1.234,50 USD"),
                        // 1,234.50 × 25,100
                        containsString("≈ 30.985.950 VND"),
                        not(containsString("Không lấy được tỷ giá")))));
    }

    @Test
    void withoutARateThePageStillShowsTheUsdTotalAndSaysSo() throws Exception {
        when(metricUpdateService.latest()).thenReturn(PARTIAL_RUN);
        when(postService.totalAdCost()).thenReturn(new BigDecimal("1234.50"));

        mockMvc.perform(get("/dashboard").with(user("viewer").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("Không lấy được tỷ giá"),
                        containsString("1.234,50 USD"),
                        not(containsString("1 USD =")),
                        not(containsString(" VND</span>")))));
    }

    @Test
    void onlyAdminsSeeTheRunButtonWhichCarriesTheCsrfField() throws Exception {
        // The button asks SecurityConfig's rule for POST /dashboard/update-metrics (sec:authorize-url).
        when(metricUpdateService.latest()).thenReturn(PARTIAL_RUN);

        mockMvc.perform(get("/dashboard").with(user("viewer").roles("USER")))
                .andExpect(content().string(allOf(not(containsString("Chạy job ngay")),
                        containsString("<span class=\"role\">USER</span>"),
                        not(containsString("<span class=\"role\">ADMIN</span>")))));
        mockMvc.perform(get("/dashboard").with(user("boss").roles("ADMIN")))
                .andExpect(content().string(allOf(containsString("Chạy job ngay"),
                        containsString("action=\"/dashboard/update-metrics\""),
                        containsString("name=\"_csrf\""),
                        containsString("<span class=\"role\">ADMIN</span>"),
                        not(containsString("<span class=\"role\">USER</span>")))));
    }

    @Test
    void runButtonStartsTheJobAndComesBackWithAMessage() throws Exception {
        when(metricUpdateService.startManual(isNull())).thenReturn(13L);

        mockMvc.perform(post("/dashboard/update-metrics").with(user("boss").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/dashboard"))
                .andExpect(flash().attribute("message", DashboardController.STARTED.formatted(13L)));
    }

    @Test
    void runButtonWhileTheJobRunsSaysSo() throws Exception {
        when(metricUpdateService.startManual(isNull())).thenThrow(new ConflictException("running"));

        mockMvc.perform(post("/dashboard/update-metrics").with(user("boss").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/dashboard"))
                .andExpect(flash().attribute("error", DashboardController.ALREADY_RUNNING));
    }

    @Test
    void runButtonNeedsAdminAndTheCsrfField() throws Exception {
        mockMvc.perform(post("/dashboard/update-metrics").with(user("viewer").roles("USER")).with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/dashboard/update-metrics").with(user("boss").roles("ADMIN")))
                .andExpect(status().isForbidden());
        verify(metricUpdateService, never()).startManual(any());
    }

    @Test
    void homeAndDashboardNeedALogin() throws Exception {
        mockMvc.perform(get("/dashboard")).andExpect(redirectedUrl("/login"));
        mockMvc.perform(get("/").with(user("viewer").roles("USER"))).andExpect(redirectedUrl("/dashboard"));
    }

    @Test
    void theRunStatusFragmentIsRenderedAloneForTheLiveRefresh() throws Exception {
        when(metricUpdateService.latest()).thenReturn(PARTIAL_RUN);

        mockMvc.perform(get("/dashboard/run-status").with(user("viewer").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(startsWith("<dl id=\"run-status\">"),
                        containsString("Thành công một phần"), not(containsString("<html")))));
        mockMvc.perform(get("/dashboard/run-status")).andExpect(redirectedUrl("/login"));
    }

    @Test
    void thePageLoadsTheChartAndLiveScriptsAndTheyAreServed() throws Exception {
        when(metricUpdateService.latest()).thenReturn(PARTIAL_RUN);

        mockMvc.perform(get("/dashboard").with(user("viewer").roles("USER")))
                .andExpect(content().string(allOf(containsString("<canvas id=\"chart\""),
                        // The page links the versioned path (the version from pom.xml), so browsers cache it safely.
                        matchesPattern("(?s).*/webjars/chart\\.js/\\d+\\.\\d+\\.\\d+/dist/chart\\.umd\\.min\\.js.*"),
                        containsString("/js/dashboard.js"),
                        containsString("<meta name=\"_csrf_header\" content=\"X-XSRF-TOKEN\">"))));
        // Version-less WebJar paths resolve to the versions pinned in pom.xml, without a login.
        for (String path : List.of("/webjars/chart.js/dist/chart.umd.min.js",
                "/webjars/sockjs-client/dist/sockjs.min.js", "/webjars/stomp__stompjs/bundles/stomp.umd.min.js",
                "/js/dashboard.js")) {
            mockMvc.perform(get(path)).andExpect(status().isOk());
        }
    }

    @Test
    void anUnexpectedErrorShowsTheErrorPageNotJson() throws Exception {
        when(metricUpdateService.latest()).thenThrow(new IllegalStateException("boom"));

        mockMvc.perform(get("/dashboard").with(user("viewer").roles("USER")))
                .andExpect(status().isInternalServerError())
                .andExpect(content().string(containsString("Đã có lỗi xảy ra")));
    }
}
