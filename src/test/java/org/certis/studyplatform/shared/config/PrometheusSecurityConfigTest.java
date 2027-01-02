package org.certis.studyplatform.shared.config;

import io.github.bucket4j.distributed.proxy.ProxyManager;
import org.certis.studyplatform.member.domain.MemberRole;
import org.certis.studyplatform.shared.security.JwtTokenProvider;
import org.certis.studyplatform.shared.security.RateLimitingFilter;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;

@SpringJUnitWebConfig(PrometheusSecurityConfigTest.TestConfig.class)
@ActiveProfiles({"dev", "monitoring"})
class PrometheusSecurityConfigTest {

    private static final String METRICS = "/actuator/prometheus";
    private static final String PASSWORD = UUID.randomUUID().toString();
    @TempDir
    static Path secrets;

    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({SecurityConfig.class, PrometheusSecurityConfig.class, CorsConfig.class, RateLimitingFilter.class})
    static class TestConfig {
        @Bean
        JwtTokenProvider jwtTokenProvider() {
            return new JwtTokenProvider(UUID.randomUUID().toString(), 60_000, 120_000);
        }

        @Bean
        ProxyManager<String> proxyManager() {
            return mock();
        }
    }

    @BeforeAll
    static void createPasswordFile() throws IOException {
        Files.writeString(secrets.resolve("password"), PASSWORD + "\n");
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("management.server.port", () -> 9091);
        registry.add("management.server.ssl.enabled", () -> true);
        registry.add("certis.monitoring.password-file", () -> secrets.resolve("password").toString());
    }

    @Autowired
    FilterChainProxy filters;

    @Test
    void allowsOnlyAuthenticatedScrapes() throws Exception {
        assertThat(status(request(9091, METRICS))).isEqualTo(401);
        assertThat(status(httpBasic("prometheus", "wrong").postProcessRequest(request(9091, METRICS))))
                .isEqualTo(401);
        assertThat(status(scrape(METRICS))).isEqualTo(200);
        assertThat(status(request(9091, METRICS))).isEqualTo(401);
    }

    @Test
    void deniesOtherEndpointsAndMethodsEvenWithScrapeCredentials() throws Exception {
        assertThat(status(scrape("/actuator/health"))).isEqualTo(403);
        assertThat(status(scrape("/actuator/env"))).isEqualTo(403);
        var head = scrape(METRICS);
        head.setMethod("HEAD");
        assertThat(status(head)).isEqualTo(403);
    }

    @Test
    void rejectsValidApiJwtOnManagementPort(@Autowired JwtTokenProvider tokens) throws Exception {
        var jwt = tokens.generateAccessToken(1L, "tester", "tester@example.org", "Tester", MemberRole.ADMIN);
        var api = request(8080, "/api/v1/admin/test");
        var management = request(9091, METRICS);
        api.addHeader("Authorization", "Bearer " + jwt.value());
        management.addHeader("Authorization", "Bearer " + jwt.value());
        assertThat(status(api)).isEqualTo(200);
        assertThat(status(management)).isEqualTo(401);
    }

    @Test
    void keepsProbesPublicAndBasicAuthOutOfTheApi() throws Exception {
        assertThat(status(request(8080, "/readyz"))).isEqualTo(200);
        assertThat(status(request(8080, "/livez"))).isEqualTo(200);
        assertThat(status(httpBasic("prometheus", PASSWORD)
                .postProcessRequest(request(8080, "/api/v1/private")))).isEqualTo(403);
    }

    private MockHttpServletRequest scrape(String path) {
        return httpBasic("prometheus", PASSWORD).postProcessRequest(request(9091, path));
    }

    private MockHttpServletRequest request(int port, String path) {
        var request = new MockHttpServletRequest("GET", path);
        request.setServletPath(path);
        request.setLocalPort(port);
        request.setSecure(port == 9091);
        return request;
    }

    private int status(MockHttpServletRequest request) throws Exception {
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();
        filters.doFilter(request, response, chain);
        if (response.getStatus() == 200) {
            assertThat(chain.getRequest()).isNotNull();
        }
        return response.getStatus();
    }
}
