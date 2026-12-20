package com.payflow.shared.time;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class CompanyClock {

    private final JdbcClient jdbc;
    private final Clock clock;

    public CompanyClock(JdbcClient jdbc) {
        this.jdbc = jdbc;
        this.clock = Clock.systemUTC();
    }

    public ZoneId zone(UUID companyId) {
        return jdbc.sql("select timezone from payflow.companies where id = :c").param("c", companyId).query(String.class)
                .optional().map(ZoneId::of).orElse(ZoneId.of("UTC"));
    }

    public LocalDate today(UUID companyId) {
        return LocalDate.now(clock.withZone(zone(companyId)));
    }
}
