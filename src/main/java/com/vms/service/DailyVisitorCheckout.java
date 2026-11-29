package com.vms.service;

import com.vms.repository.VisitorRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;

@Component
public class DailyVisitorCheckout {

    public static final String TIME_ZONE = "Asia/Kolkata";
    public static final ZoneId ZONE_ID = ZoneId.of(TIME_ZONE);

    private static final Logger logger = LoggerFactory.getLogger(DailyVisitorCheckout.class);
    private static final LocalTime CLOSING_TIME = LocalTime.of(18, 0);

    private final VisitorRepository visitorRepository;

    public DailyVisitorCheckout(VisitorRepository visitorRepository) {
        this.visitorRepository = visitorRepository;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "0 0 18 * * *", zone = TIME_ZONE)
    public void closeVisits() {
        LocalDateTime now = LocalDateTime.now(ZONE_ID);
        LocalDateTime cutoff = now.toLocalDate().atTime(CLOSING_TIME);
        if (now.isBefore(cutoff)) {
            cutoff = cutoff.minusDays(1);
        }

        int closed = visitorRepository.closeOpenVisitsThrough(cutoff);
        if (closed > 0) {
            logger.info("Automatically checked out {} visits through {} IST", closed, cutoff);
        }
    }
}
