package com.vms.service;

import com.vms.repository.VisitorRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;

@Component
@ConditionalOnProperty(name = "vms.checkout.enabled", havingValue = "true", matchIfMissing = true)
public class DailyVisitorCheckout {

    public static final String TIME_ZONE = "Asia/Kolkata";
    public static final ZoneId ZONE_ID = ZoneId.of(TIME_ZONE);

    private static final Logger logger = LoggerFactory.getLogger(DailyVisitorCheckout.class);
    private static final LocalTime CLOSING_TIME = LocalTime.of(18, 0);

    private final VisitorRepository visitorRepository;
    private final JdbcClient jdbc;
    private final boolean centralized;

    public DailyVisitorCheckout(VisitorRepository visitorRepository, JdbcClient jdbc,
                                @Value("${vms.centralized.enabled:false}") boolean centralized) {
        this.visitorRepository = visitorRepository;
        this.jdbc = jdbc;
        this.centralized = centralized;
    }

    @Transactional
    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "0 0 18 * * *", zone = TIME_ZONE)
    public void closeVisits() {
        LocalDateTime now = LocalDateTime.now(ZONE_ID);
        LocalDateTime cutoff = now.toLocalDate().atTime(CLOSING_TIME);
        if (now.isBefore(cutoff)) {
            cutoff = cutoff.minusDays(1);
        }

        int closed = centralized
                ? visitorRepository.closeCentralizedOpenVisitsThrough(cutoff)
                : visitorRepository.closeOpenVisitsThrough(cutoff);
        if (centralized) {
            jdbc.sql("""
                    UPDATE visit_handovers h SET closed_at = now()
                    FROM visitors v WHERE v.id = h.visit_id AND h.closed_at IS NULL
                      AND (v.check_out_time IS NOT NULL OR v.status IN ('COMPLETED', 'CHECKED_OUT', 'REJECTED'))
                    """).update();
        }
        if (closed > 0) {
            logger.info("Automatically checked out {} visits through {} IST", closed, cutoff);
        }
    }
}
