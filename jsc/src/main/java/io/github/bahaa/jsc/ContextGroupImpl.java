package io.github.bahaa.jsc;

import io.github.bahaa.jsc.ffm.javascript_hh.JSShouldTerminateCallback;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.ref.Reference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import static io.github.bahaa.jsc.ffm.javascript_h.*;
import static io.github.bahaa.jsc.ffm.javascript_hh.JSContextGroupClearExecutionTimeLimit;
import static io.github.bahaa.jsc.ffm.javascript_hh.JSContextGroupSetExecutionTimeLimit;


class ContextGroupImpl extends NativeObject implements ContextGroup {

    private static final double MIN_POLL_SECONDS = 0.002d; // 2ms initial delay (skips fast evals)
    private static final double MAX_POLL_SECONDS = 0.025d; // 25ms max latency when cancelling

    private final boolean owner;
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private final Arena upcallArena = Arena.ofAuto();
    private final MemorySegment terminateCallback;
    private double currentPollSeconds = MIN_POLL_SECONDS;
    private boolean watchdogArmed = false;
    private volatile boolean closed = false;
    private volatile boolean cleaning = false;
    private volatile Thread activeThread = null;
    private int enteredCount = 0;

    private ContextGroupImpl() {
        this.owner = true;
        super(JSContextGroupCreate());
        this.terminateCallback = JSShouldTerminateCallback.allocate(this::onShouldTerminate, this.upcallArena);
    }

    private ContextGroupImpl(final MemorySegment pointer) {
        if (pointer == null || pointer.equals(MemorySegment.NULL)) {
            throw new IllegalArgumentException("ContextGroup pointer cannot be null");
        }
        JSContextGroupRetain(pointer);
        this.owner = true;
        super(pointer);
        this.terminateCallback = JSShouldTerminateCallback.allocate(this::onShouldTerminate, this.upcallArena);
    }

    public static ContextGroup create() {
        return new ContextGroupImpl();
    }

    @Override
    public MemorySegment pointer() {
        if (this.closed) {
            throw new ScriptException("ContextGroup is already closed");
        }
        return super.pointer();
    }

    @Override
    public void enter() {
        final var current = Thread.currentThread();

        if (this.activeThread == current) {
            if (this.closed) {
                throw new ScriptException("ContextGroup is already closed");
            }
            this.enteredCount++;
            return;
        }

        acquireForUserThread(current);

        try {
            if (this.closed) {
                this.lock.unlock();
                throw new ScriptException("ContextGroup is already closed");
            }
            this.activeThread = current;
            this.enteredCount = 1;
            this.currentPollSeconds = MIN_POLL_SECONDS;
            armWatchdog(this.currentPollSeconds);
        } catch (final Throwable t) {
            if (this.lock.isHeldByCurrentThread()) {
                this.lock.unlock();
            }
            throw t;
        }
    }

    private void acquireForUserThread(final Thread current) {
        while (!this.lock.tryLock()) {
            if (this.cleaning) {
                // Cleaner thread is releasing native handles; wait briefly for it to finish
                Thread.onSpinWait();
                continue;
            }
            final var holder = this.activeThread;
            // Re-check cleaning in case Cleaner-0 released the lock between tryLock() and reading activeThread
            if (holder == null || this.cleaning) {
                continue;
            }
            throw new IllegalStateException(
                    "Multi-threaded access requested by thread '%s' but ContextGroup is currently entered by thread '%s'"
                            .formatted(current.getName(), holder.getName()));
        }
    }

    @Override
    public void leave() {
        final var current = Thread.currentThread();
        if (this.activeThread != current || !this.lock.isHeldByCurrentThread()) {
            throw new IllegalStateException(
                    "Cannot leave ContextGroup from thread '%s' which has not entered it"
                            .formatted(current.getName()));
        }

        this.enteredCount--;
        if (this.enteredCount == 0) {
            disarmWatchdogIfNeeded();
            this.activeThread = null;
            this.lock.unlock();
        }
    }

    @Override
    public void close() {
        lockBlocking();
        try {
            if (!this.closed) {
                this.closed = true;
                if (this.cleanable != null) {
                    this.cleanable.clean();
                }
            }
        } finally {
            unlockBlocking();
        }
    }

    @Override
    protected ObjectCleaner cleaner() {
        return this.owner ? new Cleaner(super.pointer()) : null;
    }

    static ContextGroupImpl wrap(final MemorySegment pointer) {
        return new ContextGroupImpl(pointer);
    }

    private boolean onShouldTerminate(final MemorySegment ctx, final MemorySegment userData) {
        if (this.cancelRequested.get()) {
            return true;
        }
        if (!this.closed) {
            this.currentPollSeconds = Math.min(this.currentPollSeconds * 2.0d, MAX_POLL_SECONDS);
            armWatchdog(this.currentPollSeconds);
        }
        return false;
    }

    private void armWatchdog(final double seconds) {
        if (!this.closed) {
            try {
                JSContextGroupSetExecutionTimeLimit(
                        super.pointer(),
                        seconds,
                        this.terminateCallback,
                        MemorySegment.NULL
                );
                this.watchdogArmed = true;
            } finally {
                Reference.reachabilityFence(this);
            }
        }
    }

    private void disarmWatchdogIfNeeded() {
        if (this.watchdogArmed && !this.closed) {
            try {
                JSContextGroupClearExecutionTimeLimit(super.pointer());
                this.watchdogArmed = false;
            } finally {
                Reference.reachabilityFence(this);
            }
        }
    }

    void requestTermination() {
        this.cancelRequested.set(true);
    }

    void clearTerminationIfNeeded() {
        this.cancelRequested.set(false);
        disarmWatchdogIfNeeded();
    }

    private static boolean isCleanerThread(final Thread thread) {
        return thread.isDaemon() && thread.getName().startsWith("Cleaner-");
    }

    void lockBlocking() {
        final var current = Thread.currentThread();
        this.lock.lock();
        if (this.activeThread == null) {
            this.activeThread = current;
            if (isCleanerThread(current)) {
                this.cleaning = true;
            }
        }
        this.enteredCount++;
    }

    void unlockBlocking() {
        final var current = Thread.currentThread();
        if (!this.lock.isHeldByCurrentThread()) {
            throw new IllegalStateException(
                    "Cannot unlock ContextGroup from thread '%s' which does not hold the lock"
                            .formatted(current.getName()));
        }
        this.enteredCount--;
        if (this.enteredCount == 0) {
            this.cleaning = false;
            this.activeThread = null;
        }
        this.lock.unlock();
    }

    void lockForCleanup() {
        final var current = Thread.currentThread();
        this.lock.lock();
        if (this.activeThread == null) {
            this.activeThread = current;
            this.cleaning = true;
        }
        this.enteredCount++;
    }

    void unlockForCleanup() {
        unlockBlocking();
    }

    private static class Cleaner extends ObjectCleaner {
        protected Cleaner(final MemorySegment pointer) {
            super(pointer);
        }

        @Override
        protected void clean(final MemorySegment pointer) {
            JSContextGroupRelease(pointer);
        }
    }
}

