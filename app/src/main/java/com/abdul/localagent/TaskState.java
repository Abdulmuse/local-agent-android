package com.abdul.localagent;

/** Task lifecycle state machine (pure, unit-tested).
 *
 *  Bug fixed 2026-12-20 (the maintainer on-device): a boolean taskRunning flag
 *  was cleared ONLY by the worker callback. If the worker hung in
 *  native model inference / a confirmation latch / log write, the flag
 *  stayed true forever, Stop only set a flag the hung thread never
 *  read, and every new command queued behind a task that did not
 *  exist ("Stopping current task, then: scroll down" forever).
 *
 *  Rules now:
 *  - Every task gets a generation number. Only the CURRENT generation
 *    may clear the state or deliver a result; a stale worker finishing
 *    late can never clobber a newer task.
 *  - Stop is an immediate hard reset: state clears NOW, generation is
 *    invalidated, the old worker (whenever it wakes) finds itself
 *    cancelled and must not act.
 *  - A new command while one runs REPLACES it immediately (barge-in):
 *    the old generation is cancelled and the new command runs now —
 *    it never waits for the old worker to finish.
 *  - Watchdog: a task with no progress heartbeat for STALE_MS (or
 *    older than ABSOLUTE_MS) is force-cleared so the UI can never
 *    wedge; simple commands work again immediately. */
public final class TaskState {
    /** No progress heartbeat for this long = wedged worker. Model
     *  inference on CPU can legitimately take tens of seconds per
     *  step, so this is generous; Stop/barge-in never wait for it. */
    public static final long STALE_MS = 120_000;
    /** Absolute ceiling (BEST model loop deadline is 300s + slack). */
    public static final long ABSOLUTE_MS = 360_000;

    private long generation = 0;
    private boolean running = false;
    private long startedMs = 0;
    private long lastProgressMs = 0;
    private String label = "";

    public synchronized boolean isRunning() { return running; }
    public synchronized long generation() { return generation; }
    public synchronized String label() { return label; }
    public synchronized long startedMs() { return startedMs; }

    /** Start a task, cancelling any previous one. Returns the new
     *  generation; the previous worker is now stale/cancelled. */
    public synchronized long begin(String label, long nowMs) {
        generation++;
        running = true;
        startedMs = nowMs;
        lastProgressMs = nowMs;
        this.label = label == null ? "" : label;
        return generation;
    }

    /** Progress heartbeat from the current generation only. */
    public synchronized void progress(long gen, long nowMs) {
        if (running && gen == generation) lastProgressMs = nowMs;
    }

    public synchronized boolean isCurrent(long gen) {
        return running && gen == generation;
    }

    /** Worker finished. Returns true only if this generation is still
     *  current (its result may be shown); stale workers return false
     *  and change nothing. State always clears for current gen. */
    public synchronized boolean finish(long gen) {
        if (!running || gen != generation) return false;
        running = false;
        label = "";
        return true;
    }

    /** Stop button / panic: immediate hard reset. Returns true if a
     *  task was actually running. Generation bump invalidates the
     *  worker even if it wakes up later. */
    public synchronized boolean forceStop() {
        boolean was = running;
        generation++;
        running = false;
        label = "";
        startedMs = 0;
        lastProgressMs = 0;
        return was;
    }

    /** Watchdog check. Force-clears a wedged task; returns true if it
     *  did. Never fires for a task making progress within budget. */
    public synchronized boolean watchdog(long nowMs) {
        if (!running) return false;
        boolean stale = nowMs - lastProgressMs > STALE_MS;
        boolean ancient = nowMs - startedMs > ABSOLUTE_MS;
        if (!stale && !ancient) return false;
        forceStop();
        return true;
    }

    public synchronized long ageMs(long nowMs) {
        return running ? Math.max(0, nowMs - startedMs) : 0;
    }
}
