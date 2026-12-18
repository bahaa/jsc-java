package io.github.bahaa.jsc;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ContextThreadingTest {

    private static void failureOrIgnored(final ScriptException ignored) {
        // Termination can surface as a ScriptException or unwind cleanly depending on HostExceptionBridge
    }

    @Test
    void sequentialThreadHoppingWorks() throws Exception {
        try (final var context = Context.create()) {
            try (final var pool = Executors.newSingleThreadExecutor()) {
                final var value = pool.submit(() -> context.eval("1 + 2", "t1.js").asInt())
                        .get(5, TimeUnit.SECONDS);
                assertEquals(3, value);
            }
            assertEquals(6, context.eval("2 * 3", "t2.js").asInt());
        }
    }

    @Test
    void concurrentEvalFailsFastWithIllegalState() throws Exception {
        final var entered = new CountDownLatch(1);
        final var release = new CountDownLatch(1);

        try (final var context = Context.create()) {
            context.bind("waitHere", (ProxyInvokable) args -> {
                entered.countDown();
                try {
                    var _ = release.await(5, TimeUnit.SECONDS);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            });

            try (final var executor = Executors.newFixedThreadPool(2)) {
                final Future<?> holder = executor.submit(() -> context.eval("waitHere()", "holder.js"));
                assertTrue(entered.await(5, TimeUnit.SECONDS));

                final Future<?> contender = executor.submit(() -> context.eval("1 + 1", "contender.js"));
                final var ex = assertThrows(ExecutionException.class, () -> contender.get(5, TimeUnit.SECONDS));
                assertInstanceOf(IllegalStateException.class, ex.getCause());

                release.countDown();
                holder.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void reentrantProxyCallbackSucceedsOnSameThread() {
        try (final var context = Context.create()) {
            context.bind("outer", (ProxyInvokable) args -> context.eval("40 + 2", "inner.js"));
            final int result = context.eval("outer()", "outer.js").asInt();
            assertEquals(42, result);
        }
    }

    @Test
    void nestedEnterAndLeaveReleasesLockOnlyOnOutermostLeave() throws Exception {
        try (final var context = Context.create()) {
            context.enter();
            try {
                context.enter();
                try {
                    assertEquals(10, context.eval("5 + 5", "nested.js").asInt());
                } finally {
                    context.leave();
                }

                // Still entered once on the current thread; another thread must still fail fast
                try (final var pool = Executors.newSingleThreadExecutor()) {
                    final var ex = assertThrows(ExecutionException.class,
                            () -> pool.submit(() -> context.eval("1", "other.js")).get(5, TimeUnit.SECONDS));
                    assertInstanceOf(IllegalStateException.class, ex.getCause());
                }
            } finally {
                context.leave();
            }

            // Outermost leave completed; another thread can now enter
            try (final var pool = Executors.newSingleThreadExecutor()) {
                final int value = pool.submit(() -> context.eval("7 * 6", "after-release.js").asInt())
                        .get(5, TimeUnit.SECONDS);
                assertEquals(42, value);
            }
        }
    }

    @Test
    void leaveWithoutEnterThrowsIllegalState() {
        try (final var context = Context.create()) {
            assertThrows(IllegalStateException.class, context::leave);
        }
    }

    @Test
    void extraLeaveAfterBalancedEnterThrowsIllegalState() {
        try (final var context = Context.create()) {
            context.enter();
            context.leave();

            assertThrows(IllegalStateException.class, context::leave);
        }
    }

    @Test
    void leaveFromWrongThreadThrowsIllegalStateAndKeepsOwnerLock() throws Exception {
        try (final var context = Context.create()) {
            context.enter();
            try {
                try (final var pool = Executors.newSingleThreadExecutor()) {
                    final var ex = assertThrows(ExecutionException.class,
                            () -> pool.submit(context::leave).get(5, TimeUnit.SECONDS));
                    assertInstanceOf(IllegalStateException.class, ex.getCause());
                }

                // Owner thread still holds the context cleanly
                assertEquals(99, context.eval("90 + 9", "still-owned.js").asInt());
            } finally {
                context.leave();
            }
        }
    }

    @Test
    void closeWithCancelTerminatesInfiniteLoopFromAnotherThread() throws Exception {
        final var started = new CountDownLatch(1);
        final var context = Context.create();
        context.bind("markStarted", (ProxyInvokable) args -> {
            started.countDown();
            return null;
        });

        try (final var executor = Executors.newFixedThreadPool(2)) {
            final var loopTask = executor.submit(() -> {
                try {
                    context.eval("markStarted(); while (true) {}", "loop.js");
                } catch (final ScriptException expected) {
                    failureOrIgnored(expected);
                }
            });

            assertTrue(started.await(5, TimeUnit.SECONDS));
            Thread.sleep(50); // Let the loop enter JSC execution

            final var closer = executor.submit(() -> context.close(true));
            closer.get(5, TimeUnit.SECONDS);
            loopTask.get(5, TimeUnit.SECONDS);
        }

        assertThrows(ScriptException.class, () -> context.eval("1", "after-close.js"));
    }

    @Test
    void closingWrappedGroupAndDoubleCloseDoNotThrow() {
        final var context = Context.create();
        final var group = context.group();

        group.close();
        group.close();
        context.close();
        context.close();
    }

    @Test
    void virtualThreadUnmountingDuringCallbackPreservesOwnership() throws Exception {
        try (final var context = Context.create();
             final var executor = Executors.newVirtualThreadPerTaskExecutor()) {

            context.bind("parkAndResume", (ProxyInvokable) args -> {
                try {
                    Thread.sleep(30);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return context.eval("20 + 22", "resumed.js");
            });

            final Future<Integer> task = executor.submit(() -> {
                assertTrue(Thread.currentThread().isVirtual());
                return context.eval("parkAndResume()", "vthread.js").asInt();
            });

            assertEquals(42, task.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void manualEnterOnVirtualThreadSurvivesCarrierHopBetweenEvals() throws Exception {
        try (final var context = Context.create();
             final var executor = Executors.newVirtualThreadPerTaskExecutor()) {

            final Future<Integer> task = executor.submit(() -> {
                context.enter();
                try {
                    final int a = context.eval("12", "step1.js").asInt();
                    Thread.sleep(30); // Unmounts virtual thread while entered in Java
                    final int b = context.eval("30", "step2.js").asInt();
                    return a + b;
                } finally {
                    context.leave();
                }
            });

            assertEquals(42, task.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void sequentialHandoffAcrossMultipleVirtualThreadsWorks() throws Exception {
        try (final var context = Context.create();
             final var executor = Executors.newVirtualThreadPerTaskExecutor()) {

            final int first = executor.submit(() -> context.eval("var x = 10; x", "vt1.js").asInt())
                    .get(5, TimeUnit.SECONDS);
            final int second = executor.submit(() -> context.eval("x + 15", "vt2.js").asInt())
                    .get(5, TimeUnit.SECONDS);

            assertEquals(10, first);
            assertEquals(25, second);
        }
    }

    @Test
    void concurrentVirtualThreadsFailFastWithIllegalState() throws Exception {
        final var entered = new CountDownLatch(1);
        final var release = new CountDownLatch(1);

        try (final var context = Context.create();
             final var executor = Executors.newVirtualThreadPerTaskExecutor()) {

            context.bind("blockVirtualThread", (ProxyInvokable) args -> {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            });

            final Future<?> holder = executor.submit(() -> context.eval("blockVirtualThread()", "vt-holder.js"));
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            final Future<?> contender = executor.submit(() -> context.eval("1 + 1", "vt-contender.js"));
            final var ex = assertThrows(ExecutionException.class, () -> contender.get(5, TimeUnit.SECONDS));
            assertInstanceOf(IllegalStateException.class, ex.getCause());

            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
        }
    }
}
