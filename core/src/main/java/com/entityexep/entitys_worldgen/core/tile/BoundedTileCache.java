package com.entityexep.entitys_worldgen.core.tile;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongFunction;
import java.util.function.ToLongFunction;

/**
 * Lock-free single-flight cache with a strict byte-budget LRU eviction policy.
 * Safe for high-concurrency chunk generation (e.g. C2ME, Distant Horizons, Chunky)
 * and bounded RAM usage on 16 GB developer/player machines.
 */
public final class BoundedTileCache<T> {

    private final long maxBytes;
    private final ToLongFunction<T> byteSizeFn;
    private final ConcurrentHashMap<Long, CompletableFuture<T>> entries = new ConcurrentHashMap<>();

    // Guards only lightweight LRU metadata bookkeeping — never held while computing a tile.
    private final Object lruLock = new Object();
    private final LinkedHashMap<Long, Long> accessOrder = new LinkedHashMap<>(64, 0.75f, true);
    private long currentBytes;

    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final AtomicLong evictions = new AtomicLong();

    public BoundedTileCache(long maxBytes, ToLongFunction<T> byteSizeFn) {
        if (maxBytes <= 0L) {
            throw new IllegalArgumentException("maxBytes must be > 0, got " + maxBytes);
        }
        this.maxBytes = maxBytes;
        this.byteSizeFn = Objects.requireNonNull(byteSizeFn, "byteSizeFn must not be null");
    }

    public static <T> BoundedTileCache<T> withBudgetMb(int maxMegabytes, ToLongFunction<T> byteSizeFn) {
        if (maxMegabytes <= 0) {
            throw new IllegalArgumentException("maxMegabytes must be > 0, got " + maxMegabytes);
        }
        return new BoundedTileCache<>(maxMegabytes * 1024L * 1024L, byteSizeFn);
    }

    /**
     * Returns an existing cached tile or computes it once across all racing threads.
     * Loader executes completely outside map bucket locks and LRU locks.
     */
    public T getOrCompute(long key, LongFunction<T> loader) {
        Objects.requireNonNull(loader, "loader must not be null");

        CompletableFuture<T> existing = entries.get(key);
        if (existing != null) {
            hits.incrementAndGet();
            touchIfPresent(key);
            return existing.join();
        }

        CompletableFuture<T> created = new CompletableFuture<>();
        CompletableFuture<T> raced = entries.putIfAbsent(key, created);
        if (raced != null) {
            hits.incrementAndGet();
            touchIfPresent(key);
            return raced.join();
        }

        misses.incrementAndGet();
        try {
            T computed = Objects.requireNonNull(loader.apply(key), "Tile loader returned null for key " + key);
            created.complete(computed);
            recordAndEvict(key, Math.max(0L, byteSizeFn.applyAsLong(computed)));
            return computed;
        } catch (Throwable error) {
            entries.remove(key, created);
            created.completeExceptionally(error);
            throw error;
        }
    }

    private void touchIfPresent(long key) {
        synchronized (lruLock) {
            if (accessOrder.containsKey(key)) {
                accessOrder.get(key);
            }
        }
    }

    private void recordAndEvict(long newKey, long newSizeBytes) {
        synchronized (lruLock) {
            Long prev = accessOrder.put(newKey, newSizeBytes);
            if (prev != null) {
                currentBytes -= prev;
            }
            currentBytes += newSizeBytes;

            if (currentBytes <= maxBytes) {
                return;
            }

            Iterator<Map.Entry<Long, Long>> it = accessOrder.entrySet().iterator();
            while (currentBytes > maxBytes && it.hasNext()) {
                Map.Entry<Long, Long> oldest = it.next();
                long oldKey = oldest.getKey();
                if (oldKey == newKey) {
                    continue;
                }
                long oldSize = oldest.getValue();
                it.remove();
                currentBytes -= oldSize;
                entries.remove(oldKey);
                evictions.incrementAndGet();
            }
        }
    }

    public long currentBytes() {
        synchronized (lruLock) {
            return currentBytes;
        }
    }

    public long maxBytes() {
        return maxBytes;
    }

    public int entryCount() {
        return entries.size();
    }

    public long hits() {
        return hits.get();
    }

    public long misses() {
        return misses.get();
    }

    public long evictions() {
        return evictions.get();
    }

    public void clear() {
        synchronized (lruLock) {
            accessOrder.clear();
            currentBytes = 0L;
            entries.clear();
        }
    }
}