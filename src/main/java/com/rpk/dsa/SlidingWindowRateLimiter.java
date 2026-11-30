package com.rpk.dsa;

/**
 * This class implements a sliding window rate limiter, which controls the rate
 * of requests over a specified time window.
 * It allows a maximum number of requests within the window and ensures that
 * requests are evenly distributed over time.
 * 
 * Implement a thread-safe TenantRateLimiter in Java that enforces a strict
 * sliding-window
 * log or sliding-window counter limit of maxRequests per windowMillis for each
 * tenantId.
 * 
 * Requirements:
 * • Must handle high concurrency across thousands of tenantIds without a global
 * lock.
 * • Prevent memory leaks from inactive tenants.
 * • Support dynamic limit updates (updateLimit) safely while traffic is
 * flowing.
 * 
 * 
 * SlidingWindowRateLimiter
 */

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

public class SlidingWindowRateLimiter {

    private static final class TenantBucket {
        final ReentrantLock lock = new ReentrantLock();
        final Deque<Long> timestamps = new ArrayDeque<>();
        int maxRequests;
        long windowMillis;
        volatile long lastSeenMillis;

        TenantBucket(int maxRequests, long windowMillis, long now) {
            this.maxRequests = maxRequests;
            this.windowMillis = windowMillis;
            this.lastSeenMillis = now;
        }
    }

    private final int defaultMaxRequests;
    private final long defaultWindowMillis;
    private final ConcurrentHashMap<String, TenantBucket> buckets = new ConcurrentHashMap<>();

    public SlidingWindowRateLimiter(int defaultMaxRequests, long defaultWindowMillis) {
        if (defaultMaxRequests <= 0 || defaultWindowMillis <= 0) {
            throw new IllegalArgumentException("Limits must be positive");
        }
        this.defaultMaxRequests = defaultMaxRequests;
        this.defaultWindowMillis = defaultWindowMillis;
    }

    public boolean allowRequest(String tenantId, long timestampMillis) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");

        TenantBucket bucket = buckets.computeIfAbsent(
                tenantId,
                id -> new TenantBucket(defaultMaxRequests, defaultWindowMillis, timestampMillis));

        bucket.lock.lock();
        try {
            bucket.lastSeenMillis = Math.max(bucket.lastSeenMillis, timestampMillis);
            long windowStart = timestampMillis - bucket.windowMillis;

            // Evict timestamps outside the active sliding window: (windowStart,
            // timestampMillis]
            while (!bucket.timestamps.isEmpty() && bucket.timestamps.peekFirst() <= windowStart) {
                bucket.timestamps.pollFirst();
            }

            if (bucket.timestamps.size() < bucket.maxRequests) {
                bucket.timestamps.addLast(timestampMillis);
                return true;
            }
            return false;
        } finally {
            bucket.lock.unlock();
        }
    }

    public void updateLimit(String tenantId, int newMaxRequests, long newWindowMillis) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (newMaxRequests <= 0 || newWindowMillis <= 0) {
            throw new IllegalArgumentException("Limits must be positive");
        }

        long now = System.currentTimeMillis();
        TenantBucket bucket = buckets.computeIfAbsent(
                tenantId,
                id -> new TenantBucket(newMaxRequests, newWindowMillis, now));

        bucket.lock.lock();
        try {
            bucket.maxRequests = newMaxRequests;
            bucket.windowMillis = newWindowMillis;
        } finally {
            bucket.lock.unlock();
        }
    }

    // Optional periodic cleanup to prevent unbounded growth from inactive tenants
    public void evictIdleTenants(long currentTimestampMillis, long idleThresholdMillis) {
        for (Map.Entry<String, TenantBucket> entry : buckets.entrySet()) {
            TenantBucket bucket = entry.getValue();
            if (currentTimestampMillis - bucket.lastSeenMillis > idleThresholdMillis) {
                if (bucket.lock.tryLock()) {
                    try {
                        if (bucket.timestamps.isEmpty() ||
                                currentTimestampMillis - bucket.lastSeenMillis > idleThresholdMillis) {
                            buckets.remove(entry.getKey(), bucket);
                        }
                    } finally {
                        bucket.lock.unlock();
                    }
                }
            }
        }
    }

    public static void main(String[] args) {
        SlidingWindowRateLimiter rateLimiter = new SlidingWindowRateLimiter(5, 1000);
        String tenantId = "tenant1";
        long now = System.currentTimeMillis();
        for (int i = 0; i < 5; i++) {
            System.out.println(rateLimiter.allowRequest(tenantId, now + i * 100));
        }
        System.out.println(rateLimiter.allowRequest(tenantId, now + 600)); // Should be false
        // Wait for the window to pass and try again
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        System.out.println(rateLimiter.allowRequest(tenantId, System.currentTimeMillis())); // Should be true

    }
}
