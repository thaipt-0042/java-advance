package com.sunasterisk.socialanalytics.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Logs out a Facebook / X session whose role no longer matches {@code APP_ADMIN_ACCOUNTS}. The role is set at
 * login and kept in the session ({@link SocialUser}), which is stored in MySQL and so survives a restart: without
 * this check, an account removed from the list kept ADMIN as long as its session lived. In both filter chains,
 * before the anonymous user is set: the request goes on as not logged in (redirect to {@code /login}, or 401 on
 * the API), and the next login gives the role of the current list.
 */
final class AdminListCheckFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AdminListCheckFilter.class);

    private final Set<SocialLoginProperties.AdminAccount> admins;
    private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();

    AdminListCheckFilter(Set<SocialLoginProperties.AdminAccount> admins) {
        this.admins = admins;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof SocialUser user
                && user.role() != SocialOAuth2UserService.roleOf(admins, user.provider(), user.getName())) {
            log.info("Logging out {}: the admin list has changed since the login", user);
            logout.logout(request, response, authentication);
        }
        chain.doFilter(request, response);
    }
}
