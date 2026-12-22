package com.cardinalstar.cubicchunks.util;

import java.util.concurrent.atomic.AtomicLong;

public final class TaskProfiler {

    /// The nanoseconds per operation, as an exponential weighted average.
    private final AtomicLong emaTiming;

    public TaskProfiler(long initialEstimation) {
        emaTiming = new AtomicLong(initialEstimation);
    }

    /// Estimates the amount of time needed to perform this task.
    public long estimate(long taskCount) {
        return emaTiming.get() * taskCount;
    }

    /// Creates a new stopwatch for this profiler. Each stopwatch must be owned by a single thread, but there can be
    /// multiple stopwatches active in parallel.
    public Stopwatch createStopwatch() {
        return new Stopwatch();
    }

    public final class Stopwatch {

        private long acc, start, objectCount;
        private boolean active;

        public void start(long objectCount) {
            this.objectCount = objectCount;
            this.acc = 0;
            this.unpause();
        }

        public void pause() {
            if (this.active) {
                this.acc += System.nanoTime() - this.start;
                this.active = false;
            }
        }

        public void unpause() {
            this.start = System.nanoTime();
            this.active = true;
        }

        public void stop() {
            this.pause();

            TaskProfiler.this.emaTiming.addAndGet(acc / objectCount);
        }
    }
}
