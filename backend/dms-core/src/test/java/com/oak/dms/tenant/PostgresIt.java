package com.oak.dms.tenant;

import org.junit.jupiter.api.Assumptions;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;

/**
 * Connection to a DISPOSABLE PostgreSQL for the database-backed tests in this package. Never defaults to anything:
 * without {@code ADMIN_LOCK_IT_URL} (and {@code ADMIN_LOCK_IT_PASSWORD}) the tests are skipped, so a normal build and
 * the running DMS database are never touched. Use a throwaway server, e.g.
 * {@code docker run --rm --tmpfs /var/lib/postgresql -e POSTGRES_PASSWORD=... -p 55432:5432 postgres:18-alpine}.
 */
final class PostgresIt {

    private PostgresIt() {
    }

    static DataSource dataSource() {
        String url = System.getenv("ADMIN_LOCK_IT_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "ADMIN_LOCK_IT_URL not set - database-backed test skipped");
        if (url.contains("dms_core_db")) {
            throw new IllegalStateException("Refusing to run against the DMS database");
        }
        DriverManagerDataSource ds = new DriverManagerDataSource(url,
                System.getenv().getOrDefault("ADMIN_LOCK_IT_USER", "postgres"),
                System.getenv().getOrDefault("ADMIN_LOCK_IT_PASSWORD", ""));
        ds.setDriverClassName("org.postgresql.Driver");
        return ds;
    }
}
