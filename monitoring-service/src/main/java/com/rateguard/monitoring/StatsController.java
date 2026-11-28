package com.rateguard.monitoring;

import com.rateguard.common.event.RateGuardEvent;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** ADMIN only (shared security chain). Read-only views for the dashboard. */
@RestController
@RequestMapping("/admin/stats")
public class StatsController {

    private final StatsService stats;
    private final AlertStore alerts;

    public StatsController(StatsService stats, AlertStore alerts) {
        this.stats = stats;
        this.alerts = alerts;
    }

    @GetMapping("/summary")
    public StatsService.Summary summary(@RequestParam(defaultValue = "60") int minutes) {
        return stats.summary(Math.max(1, Math.min(minutes, 240)));
    }

    @GetMapping("/top-rejected")
    public List<StatsService.NamedCount> topRejected(@RequestParam(defaultValue = "60") int minutes) {
        return stats.summary(Math.max(1, Math.min(minutes, 240))).topRejectedApis();
    }

    @GetMapping("/redis-health")
    public StatsService.RedisHealth redisHealth() {
        return stats.redisHealth();
    }

    @GetMapping("/alerts")
    public List<RateGuardEvent> alerts(@RequestParam(defaultValue = "50") int limit) {
        return alerts.recent(Math.max(1, Math.min(limit, 200)));
    }
}
