package org.certis.studyplatform.shared.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Status;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DbHealthIndicatorTest {

    private final DataSource primary = mock(DataSource.class);
    private final DataSource jooq = mock(DataSource.class);
    private final DbHealthIndicator indicator = new DbHealthIndicator(primary, jooq);

    @AfterEach
    void tearDown() {
        indicator.shutdown();
    }

    @Test
    void returnsBothConnectionsWhenHealthy() throws SQLException {
        Connection first = stubConnection(primary, true);
        Connection second = stubConnection(jooq, true);

        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
        verify(first).close();
        verify(second).close();
    }

    @Test
    void reportsFailedPrimaryEvenWhenJooqIsHealthy() throws SQLException {
        when(primary.getConnection()).thenThrow(new SQLException("pool unavailable"));
        Connection connection = stubConnection(jooq, true);

        var health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("dataSource", "DOWN")
                .containsEntry("jooqDataSource", "UP");
        verify(connection).close();
    }

    @Test
    void closesInvalidJooqConnectionAndReportsFailure() throws SQLException {
        stubConnection(primary, true);
        Connection connection = stubConnection(jooq, false);

        var health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("dataSource", "UP")
                .containsEntry("jooqDataSource", "DOWN");
        verify(connection).close();
    }

    @Test
    void interruptsBothWaitersWithinOneDeadlineAndRecovers() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(2);
        for (DataSource source : new DataSource[]{primary, jooq}) {
            Connection recovered = mock(Connection.class);
            when(recovered.isValid(1)).thenReturn(true);
            when(source.getConnection()).thenAnswer(invocation -> {
                try {
                    Thread.sleep(10_000);
                    throw new SQLException("not interrupted");
                } catch (InterruptedException e) {
                    interrupted.countDown();
                    Thread.currentThread().interrupt();
                    throw new SQLException(e);
                }
            }).thenReturn(recovered);
        }

        var health = assertTimeout(Duration.ofSeconds(3), indicator::health);

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);
    }

    private Connection stubConnection(DataSource source, boolean valid) throws SQLException {
        Connection connection = mock(Connection.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.isValid(1)).thenReturn(valid);
        return connection;
    }
}
