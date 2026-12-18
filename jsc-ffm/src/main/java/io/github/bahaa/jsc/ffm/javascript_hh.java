package io.github.bahaa.jsc.ffm;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;

public class javascript_hh extends javascript_h {

    /**
     * {@snippet lang = c:
     * void JSContextGroupSetExecutionTimeLimit(JSContextGroupRef group, double limit, JSShouldTerminateCallback callback, void *context)
     *}
     */
    public static void JSContextGroupSetExecutionTimeLimit(
            final MemorySegment group,
            final double limit,
            final MemorySegment callback,
            final MemorySegment context
    ) {
        final var mh$ = JSContextGroupSetExecutionTimeLimit.HANDLE;
        try {
            mh$.invokeExact(group, limit, callback, context);
        } catch (final Throwable ex$) {
            throw new AssertionError("should not reach here", ex$);
        }
    }

    /**
     * {@snippet lang = c:
     * void JSContextGroupClearExecutionTimeLimit(JSContextGroupRef group)
     *}
     */
    public static void JSContextGroupClearExecutionTimeLimit(final MemorySegment group) {
        final var mh$ = JSContextGroupClearExecutionTimeLimit.HANDLE;
        try {
            mh$.invokeExact(group);
        } catch (final Throwable ex$) {
            throw new AssertionError("should not reach here", ex$);
        }
    }

    private enum JSContextGroupSetExecutionTimeLimit {
        ;
        public static final FunctionDescriptor DESC = FunctionDescriptor.ofVoid(
                C_POINTER,
                C_DOUBLE,
                C_POINTER,
                C_POINTER
        );

        public static final MemorySegment ADDR = SYMBOL_LOOKUP
                .find("JSContextGroupSetExecutionTimeLimit")
                .orElseThrow(() -> new UnsatisfiedLinkError("unresolved symbol: JSContextGroupSetExecutionTimeLimit"));

        public static final MethodHandle HANDLE = Linker.nativeLinker().downcallHandle(ADDR, DESC);
    }

    private enum JSContextGroupClearExecutionTimeLimit {
        ;
        public static final FunctionDescriptor DESC = FunctionDescriptor.ofVoid(
                C_POINTER
        );

        public static final MemorySegment ADDR = SYMBOL_LOOKUP
                .find("JSContextGroupClearExecutionTimeLimit")
                .orElseThrow(() -> new UnsatisfiedLinkError("unresolved symbol: JSContextGroupClearExecutionTimeLimit"));

        public static final MethodHandle HANDLE = Linker.nativeLinker().downcallHandle(ADDR, DESC);
    }

    /**
     * {@snippet lang = c:
     * typedef bool (*JSShouldTerminateCallback)(JSContextRef, void *)
     *}
     */
    public interface JSShouldTerminateCallback {

        FunctionDescriptor $DESC = FunctionDescriptor.of(
                C_BOOL,
                C_POINTER,
                C_POINTER
        );
        MethodHandle UP$MH = upcallHandle();

        static MemorySegment allocate(final JSShouldTerminateCallback fi, final Arena arena) {
            return Linker.nativeLinker().upcallStub(UP$MH.bindTo(fi), $DESC, arena);
        }

        boolean apply(MemorySegment ctx, MemorySegment context);

        private static MethodHandle upcallHandle() {
            try {
                return MethodHandles.lookup().findVirtual(
                        JSShouldTerminateCallback.class,
                        "apply",
                        $DESC.toMethodType()
                );
            } catch (final ReflectiveOperationException ex) {
                throw new ExceptionInInitializerError(ex);
            }
        }
    }
}
