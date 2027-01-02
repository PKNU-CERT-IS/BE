package org.certis.studyplatform.shared.config;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Component("dbHealthIndicator")
@Profile("dev")
public class DbHealthIndicator implements HealthIndicator {

    // 두 풀이 동시에 응답하지 않아도 검사 요청이 무한히 쌓이지 않도록 제한한다.
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2),
            Thread.ofPlatform().daemon().name("db-health-", 0).factory());
    private final List<Callable<Boolean>> checks;

    public DbHealthIndicator(@Qualifier("dataSource") DataSource primary,
                             @Qualifier("jooqDataSource") DataSource jooq) {
        checks = List.of(() -> isValid(primary), () -> isValid(jooq));
    }

    @Override
    public Health health() {
        try {
            // 두 검사에 한 번의 제한 시간을 적용하고 미완료 작업은 인터럽트한다.
            var results = executor.invokeAll(checks, 2, TimeUnit.SECONDS);
            Status primary = status(results.get(0));
            Status jooq = status(results.get(1));
            return (primary == Status.UP && jooq == Status.UP ? Health.up() : Health.down())
                    .withDetail("dataSource", primary.getCode())
                    .withDetail("jooqDataSource", jooq.getCode())
                    .build();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Health.down().build();
        } catch (RejectedExecutionException e) {
            return Health.down().build();
        }
    }

    private static boolean isValid(DataSource source) throws SQLException {
        try (Connection connection = source.getConnection()) {
            return connection.isValid(1);
        }
    }

    private static Status status(Future<Boolean> check) {
        return check.state() == Future.State.SUCCESS && check.resultNow() ? Status.UP : Status.DOWN;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
