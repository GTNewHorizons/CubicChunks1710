package com.cardinalstar.cubicchunks.server;

import com.cardinalstar.cubicchunks.CubicChunksConfig;

import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;

/// How long the dimensions may load cubes in a server tick: each at least [#MINIMUM] as long as it has any to load, and
/// longer while the whole tick, with what the dimensions after it are expected to load, stays under
/// [CubicChunksConfig#chunkLoadingTickTarget]. A server whose ticks are full without loading keeps to the minimum.
public final class LoadBudget {

    public static final LoadBudget INSTANCE = new LoadBudget();

    static final long MINIMUM = 10_000_000;

    /// What the last ticks took without loading. Two seconds: work done once a second counts as every tick's.
    private final long[] rests = new long[40];
    private int nextRest;
    private long expectedRest;

    /// What each dimension loaded of its minimum in this tick, and in the last one if its turn is still to come.
    private Int2LongOpenHashMap minimums = new Int2LongOpenHashMap(), pendingMinimums = new Int2LongOpenHashMap();
    /// The sum of the pending minimums.
    private long reserved;

    private boolean ticking;
    private long tickStart, loaded;

    /// What a populated cube costs, which only wants its light, and one that is populated (with its whole column) or
    /// loaded: more than about six in seven do.
    private long lightCost = 1_000_000, populationCost = 5_000_000;

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onTickStart(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.START) startTick(System.nanoTime());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onTickEnd(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) endTick(System.nanoTime());
    }

    void startTick(long now) {
        ticking = true;
        tickStart = now;
        loaded = 0;

        Int2LongOpenHashMap last = minimums;
        minimums = pendingMinimums;
        minimums.clear();
        pendingMinimums = last;
        reserved = 0;
        for (long minimum : last.values()) reserved += minimum;
    }

    void endTick(long now) {
        if (!ticking) return;
        ticking = false;

        rests[nextRest] = now - tickStart - loaded;
        nextRest = (nextRest + 1) % rests.length;

        // The second longest, so that a single hitch does not stop the loading for two seconds.
        long longest = 0, second = 0;
        for (long rest : rests) {
            if (rest > longest) {
                second = longest;
                longest = rest;
            } else if (rest > second) {
                second = rest;
            }
        }
        expectedRest = second;
    }

    /// To be called before a dimension loads, which no longer needs its reserved time then.
    void startDimension(int dimension) {
        reserved -= pendingMinimums.remove(dimension);
    }

    void endDimension(int dimension, long ns) {
        minimums.put(dimension, Math.min(ns, MINIMUM));
    }

    /// Whether a dimension that began loading at `start` may load another cube.
    boolean allows(long now, long start, boolean populated) {
        if (now - start < MINIMUM) return true;
        if (!ticking) return false;

        long rest = Math.max(expectedRest, now - tickStart - loaded);
        return rest + loaded + reserved + (populated ? lightCost : populationCost) <= target();
    }

    void spent(long ns, boolean populated) {
        loaded += ns;
        if (populated) {
            lightCost = adjust(lightCost, ns);
        } else {
            populationCost = adjust(populationCost, ns);
        }
    }

    /// Settles where the steps up and down balance, whatever the size of the outliers.
    private static long adjust(long cost, long ns) {
        return ns > cost ? cost + cost / 5 : cost - cost / 32;
    }

    static long target() {
        return CubicChunksConfig.chunkLoadingTickTarget * 1_000_000L;
    }
}
