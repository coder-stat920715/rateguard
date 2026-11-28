package com.rateguard.monitoring;

import com.rateguard.common.event.RateGuardEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import org.springframework.stereotype.Component;

/** Last 200 alerts, newest first. */
@Component
public class AlertStore {

    private static final int MAX = 200;
    private final Deque<RateGuardEvent> alerts = new ArrayDeque<>();

    public synchronized void add(RateGuardEvent alert) {
        alerts.addFirst(alert);
        while (alerts.size() > MAX) {
            alerts.removeLast();
        }
    }

    public synchronized List<RateGuardEvent> recent(int limit) {
        List<RateGuardEvent> copy = new ArrayList<>(alerts);
        return Collections.unmodifiableList(copy.subList(0, Math.min(limit, copy.size())));
    }
}
