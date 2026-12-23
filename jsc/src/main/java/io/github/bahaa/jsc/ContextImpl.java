package io.github.bahaa.jsc;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.ref.Reference;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import static io.github.bahaa.jsc.ffm.javascript_h$shared.C_POINTER;
import static io.github.bahaa.jsc.ffm.javascript_h.*;

class ContextImpl extends NativeObject implements Context {

    private static final ThreadLocal<ArrayDeque<ContextImpl>> CURRENT = ThreadLocal.withInitial(ArrayDeque::new);

    private final boolean owner;
    private final ContextGroupImpl contextGroup;
    private volatile boolean closed = false;

    @Override
    public void enter() {
        if (this.closed) {
            throw new ScriptException("Context is already closed");
        }
        this.contextGroup.enter();
        if (this.closed) {
            this.contextGroup.leave();
            throw new ScriptException("Context is already closed");
        }
        CURRENT.get().push(this);
    }

    private ContextImpl() {
        final var ctxPtr = JSGlobalContextCreate(MemorySegment.NULL);
        this.owner = true;
        this.contextGroup = ContextGroupImpl.wrap(JSContextGetGroup(ctxPtr));
        super(ctxPtr);
    }

    private ContextImpl(final MemorySegment pointer) {
        if (pointer == null || pointer.equals(MemorySegment.NULL)) {
            throw new IllegalArgumentException("Context pointer cannot be null");
        }
        this.owner = false;
        super(pointer);
        this.contextGroup = ContextGroupImpl.wrap(JSContextGetGroup(super.pointer()));
    }

    public static Context create() {
        return new ContextImpl();
    }

    static ContextImpl wrap(final MemorySegment pointer) {
        return new ContextImpl(pointer);
    }

    @Override
    public ContextGroup group() {
        return this.contextGroup;
    }

    @Override
    @SuppressWarnings("resource")
    public void leave() {
        final var stack = CURRENT.get();
        if (stack.peek() != this) {
            throw new IllegalStateException(
                    "Cannot leave Context that is not at the top of the current thread's stack");
        }
        var _ = stack.pop();
        if (stack.isEmpty()) {
            CURRENT.remove();
        }
        this.contextGroup.leave();
    }

    @Override
    public Value asValue(final Object value) {
        enter();
        try {
            return asValueUnchecked(value);
        } finally {
            leave();
            Reference.reachabilityFence(this);
        }
    }

    @Override
    public MemorySegment pointer() {
        if (this.closed) {
            throw new ScriptException("Context is already closed");
        }
        return super.pointer();
    }

    @Override
    public Value eval(final String source, final String sourceName) {
        Objects.requireNonNull(source, "source");
        enter();
        try (final var arena = Arena.ofConfined();
             final var jsScript = JsString.from(source);
             final var sourceUrl = sourceName == null ? null : JsString.from(sourceName)) {
            final var exceptionOut = arena.allocate(C_POINTER);
            final var result = JSEvaluateScript(
                    pointer(),
                    jsScript.pointer(),
                    MemorySegment.NULL, // thisObject (null = global object)
                    sourceUrl == null ? MemorySegment.NULL : sourceUrl.pointer(),
                    1, // startingLineNumber
                    exceptionOut
            );
            checkException(exceptionOut);
            return ValueImpl.from(this, result);
        } finally {
            leave();
            Reference.reachabilityFence(this);
        }
    }

    public void checkException(final MemorySegment exceptionOut) {
        final var exception = exceptionOut.get(C_POINTER, 0);
        if (!exception.equals(MemorySegment.NULL)) {
            HostExceptionBridge.throwJavaException(pointer(), exception);
        }
    }

    @Override
    public void bind(final String key, final Proxy proxy) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(proxy, "proxy");
        enter();
        try (final var arena = Arena.ofConfined();
             final var jsKey = JsString.from(key)) {
            final var exceptionOut = arena.allocate(C_POINTER);
            final var globalObj = JSContextGetGlobalObject(pointer());
            final var proxyRef = ProxyFactory.make(pointer(), proxy);
            JSObjectSetProperty(
                    pointer(),
                    globalObj,
                    jsKey.pointer(),
                    proxyRef,
                    kJSPropertyAttributeNone(),
                    exceptionOut
            );
            checkException(exceptionOut);
        } finally {
            leave();
            Reference.reachabilityFence(this);
        }
    }

    static ContextImpl current() {
        final var current = CURRENT.get().peek();
        if (current == null) {
            throw new IllegalStateException("No active Context on the current thread");
        }
        return current;
    }

    Value asValueUnchecked(final Object value) {
        return switch (value) {
            case null -> ValueImpl.from(this, JSValueMakeNull(pointer()));
            case final Value existing -> {
                if (!(existing instanceof final ValueImpl impl)
                        || !JSContextGetGroup(impl.context()).equals(this.contextGroup.pointer())) {
                    throw new IllegalArgumentException("Value belongs to a different Context");
                }
                yield existing;
            }
            case final Proxy proxy -> ValueImpl.from(this, ProxyFactory.make(pointer(), proxy));
            case final String str -> {
                try (final var jsStr = JsString.from(str)) {
                    yield ValueImpl.from(this, JSValueMakeString(pointer(), jsStr.pointer()));
                }
            }
            case final Boolean b -> ValueImpl.from(this, JSValueMakeBoolean(pointer(), b));
            case final Byte b -> ValueImpl.from(this, JSValueMakeNumber(pointer(), b.doubleValue()));
            case final Short s -> ValueImpl.from(this, JSValueMakeNumber(pointer(), s.doubleValue()));
            case final Integer i -> ValueImpl.from(this, JSValueMakeNumber(pointer(), i.doubleValue()));
            case final Long l -> {
                // Preserve precision: safe integers become JS Number; larger 64-bit longs become JS BigInt
                if (l >= ValueImpl.MIN_SAFE_INTEGER && l <= ValueImpl.MAX_SAFE_INTEGER) {
                    yield ValueImpl.from(this, JSValueMakeNumber(pointer(), l.doubleValue()));
                }
                yield makeBigInt(l.toString());
            }
            case final Float f -> ValueImpl.from(this, JSValueMakeNumber(pointer(), f.doubleValue()));
            case final Double d -> ValueImpl.from(this, JSValueMakeNumber(pointer(), d));
            case final BigInteger bi -> makeBigInt(bi.toString());

            case final List<?> list -> ValueImpl.from(this, ProxyFactory.make(pointer(), Proxies.ofList(list)));
            case final Map<?, ?> map -> {
                @SuppressWarnings("unchecked") final var stringMap = (Map<String, Object>) map;
                yield ValueImpl.from(this, ProxyFactory.make(pointer(), Proxies.ofMap(stringMap)));
            }

            case final Record rec -> ValueImpl.from(this, ProxyFactory.make(pointer(), Proxies.ofRecord(rec)));
            default -> ValueImpl.from(this, ProxyFactory.make(pointer(), Proxies.ofOpaque(value)));
        };
    }

    @Override
    public void close(final boolean cancelIfExecuting) {
        if (cancelIfExecuting) {
            if (this.closed) {
                return;
            }
            this.contextGroup.requestTermination();
            this.contextGroup.lockBlocking();
            try {
                if (!this.closed) {
                    this.closed = true;
                    if (this.cleanable != null) {
                        this.cleanable.clean();
                    }
                    this.contextGroup.clearTerminationIfNeeded();
                }
            } finally {
                this.contextGroup.unlockBlocking();
                Reference.reachabilityFence(this);
            }
            return;
        }

        this.contextGroup.lockBlocking();
        try {
            if (!this.closed) {
                this.closed = true;
                if (this.cleanable != null) {
                    this.cleanable.clean();
                }
            }
        } finally {
            this.contextGroup.unlockBlocking();
        }
    }

    @Override
    protected ObjectCleaner cleaner() {
        return this.owner ? new Cleaner(super.pointer(), this.contextGroup) : null;
    }

    private Value makeBigInt(final String decimalString) {
        try (final var arena = Arena.ofConfined();
             final var jsStr = JsString.from(decimalString)) {
            final var exceptionOut = arena.allocate(C_POINTER);
            final var bigIntPtr = JSBigIntCreateWithString(pointer(), jsStr.pointer(), exceptionOut);
            checkException(exceptionOut);
            return ValueImpl.from(this, bigIntPtr);
        }
    }

    private static class Cleaner extends ObjectCleaner {
        private final ContextGroupImpl contextGroup;

        protected Cleaner(final MemorySegment pointer, final ContextGroupImpl contextGroup) {
            super(pointer);
            this.contextGroup = contextGroup;
        }

        @Override
        protected void clean(final MemorySegment pointer) {
            this.contextGroup.lockForCleanup();
            try {
                JSGlobalContextRelease(pointer);
            } finally {
                this.contextGroup.unlockForCleanup();
            }
        }
    }

    @SuppressWarnings("resource")
    static <T> T inUpcall(final MemorySegment ctxPointer, final Supplier<T> action) {
        final var globalCtxPointer = JSContextGetGlobalContext(ctxPointer);
        final var stack = CURRENT.get();
        final var top = stack.peek();

        // Fast path: the active Context on this thread already matches the incoming JSContextRef
        if (top != null && !top.closed && top.pointer().equals(globalCtxPointer)) {
            return action.get();
        }

        // Cross-context call (or callback triggered directly from native):
        // temporarily push a non-owning wrapper onto the stack for the duration of the upcall
        final var upcallContext = wrap(globalCtxPointer);
        stack.push(upcallContext);
        try {
            return action.get();
        } finally {
            stack.pop();
            if (stack.isEmpty()) {
                CURRENT.remove();
            }
        }
    }

    void unprotectValue(final MemorySegment valuePointer) {
        if (this.closed) {
            return;
        }
        this.contextGroup.lockForCleanup();
        try {
            if (!this.closed) {
                JSValueUnprotect(super.pointer(), valuePointer);
            }
        } finally {
            this.contextGroup.unlockForCleanup();
            Reference.reachabilityFence(this);
        }
    }
}
