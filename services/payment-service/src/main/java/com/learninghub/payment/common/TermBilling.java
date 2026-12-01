package com.learninghub.payment.common;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;

/**
 * Terms are owned by schedule-service; payment-service only stores their ids (Ask 46).
 * Reads GET /api/schedule/terms (the caller's token is forwarded by ServiceClient) and caches the list
 * for 60 s. Raising a term invoice from it is done in PaymentService.
 */
@Component
public class TermBilling {
    public static final BigDecimal PER_SUBJECT = new BigDecimal("320.00");
    private static final long TTL_MS = 60_000;
    private static final ParameterizedTypeReference<List<Map<String, Object>>> LIST = new ParameterizedTypeReference<>() {};

    private final ServiceClient client;
    private volatile List<Map<String, Object>> cachedTerms = List.of();
    private volatile long cachedAt;

    public TermBilling(ServiceClient client) {
        this.client = client;
    }

    /** All terms from schedule-service ({id, name, start, end, current, ...}); empty when unavailable. */
    public List<Map<String, Object>> terms() {
        long now = System.currentTimeMillis();
        if (!cachedTerms.isEmpty() && now - cachedAt < TTL_MS) return cachedTerms;
        List<Map<String, Object>> t = client.get("schedule-service", "/api/schedule/terms", LIST, List.of());
        if (!t.isEmpty()) { cachedTerms = t; cachedAt = now; }
        return t;
    }

    /** Term name for an id; null when unknown. */
    public String termName(String termId) {
        if (termId == null) return null;
        for (Map<String, Object> t : terms()) if (termId.equals(String.valueOf(t.get("id")))) return (String) t.get("name");
        return null;
    }

    /** The term flagged current by schedule-service; null when unavailable. */
    public Map<String, Object> currentTerm() {
        for (Map<String, Object> t : terms()) if (Boolean.TRUE.equals(t.get("current"))) return t;
        return null;
    }
}
