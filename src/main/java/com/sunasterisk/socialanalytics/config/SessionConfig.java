package com.sunasterisk.socialanalytics.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.session.jdbc.MySqlJdbcIndexedSessionRepositoryCustomizer;

/**
 * Login sessions in MySQL (Spring Session JDBC). The repository adds a session attribute with a plain
 * {@code INSERT}: two requests of the same session adding the same attribute at once (two quick posts of the
 * dashboard form, each with its flash message) made the second fail on the primary key. MySQL's customizer turns
 * that statement into {@code INSERT ... ON DUPLICATE KEY UPDATE}.
 */
@Configuration(proxyBeanMethods = false)
public class SessionConfig {

    @Bean
    SessionRepositoryCustomizer<JdbcIndexedSessionRepository> mySqlSessionRepositoryCustomizer() {
        return new MySqlJdbcIndexedSessionRepositoryCustomizer();
    }
}
