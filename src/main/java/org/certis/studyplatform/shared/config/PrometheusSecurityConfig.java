package org.certis.studyplatform.shared.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.Assert;

import java.nio.file.Files;
import java.nio.file.Path;

@Configuration(proxyBeanMethods = false)
@Profile("dev & monitoring")
public class PrometheusSecurityConfig {

    @Bean
    @Order(1)
    SecurityFilterChain prometheusFilterChain(
            HttpSecurity http, PasswordEncoder encoder,
            @Value("${management.server.port}") int port,
            @Value("${management.server.ssl.enabled:false}") boolean tlsEnabled,
            @Value("${certis.monitoring.password-file}") Path passwordFile) throws Exception {
        Assert.state(tlsEnabled && port > 0, "Prometheus requires a dedicated HTTPS port");
        String password = Files.readString(passwordFile).strip();
        Assert.hasText(password, "Prometheus password file must not be empty");

        // 전용 계정을 이 필터 체인에만 등록해 API 사용자 인증과 분리한다.
        var scraper = User.withUsername("prometheus")
                .password(encoder.encode(password))
                .authorities("METRICS_READ")
                .build();
        var provider = new DaoAuthenticationProvider(new InMemoryUserDetailsManager(scraper));
        provider.setPasswordEncoder(encoder);

        return http
                .securityMatcher(request -> request.getLocalPort() == port)
                .authenticationManager(new ProviderManager(provider))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/prometheus").hasAuthority("METRICS_READ")
                        .anyRequest().denyAll())
                .httpBasic(basic -> basic.realmName("prometheus"))
                .build();
    }
}
