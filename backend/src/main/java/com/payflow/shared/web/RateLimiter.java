package com.payflow.shared.web;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.payflow.shared.error.ApiException;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
public class RateLimiter {

    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofHours(2))
            .maximumSize(100_000)
            .build();

    public void check(String scope, String key, int capacity, Duration window) {
        if (!bucket(scope, key, capacity, window).tryConsume(1)) {
            throw ApiException.rateLimited();
        }
    }

    public void refund(String scope, String key, int capacity, Duration window) {
        bucket(scope, key, capacity, window).addTokens(1);
    }

    private Bucket bucket(String scope, String key, int capacity, Duration window) {
        return buckets.get(scope + ":" + key, k -> Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(capacity).refillIntervally(capacity, window).build())
                .build());
    }
}
