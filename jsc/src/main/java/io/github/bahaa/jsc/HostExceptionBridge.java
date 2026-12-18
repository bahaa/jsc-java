package io.github.bahaa.jsc;

import io.github.bahaa.jsc.ffm.JSClassDefinition;
import io.github.bahaa.jsc.ffm.JSObjectFinalizeCallback;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static io.github.bahaa.jsc.ffm.javascript_h$shared.C_POINTER;
import static io.github.bahaa.jsc.ffm.javascript_h.*;

enum HostExceptionBridge {
    ;

    private static final GenerationalArena<Throwable> EXCEPTIONS = new GenerationalArena<>();
    private static final MemorySegment HANDLE_CLASS_DEF = constructHandleClassDef();
    private static final String CAUSE_PROPERTY = "__java_cause__";

    /**
     * Creates a native JS Error object and attaches a non-enumerable, GC-tracked handle
     * pointing to the original Java Throwable.
     */
    public static MemorySegment makeJsError(final MemorySegment context, final Throwable throwable) {
        final var message = throwable.getMessage() != null
                ? throwable.getMessage()
                : throwable.getClass().getName();

        try (final var arena = Arena.ofConfined();
             final var jsMsg = JsString.from(message);
             final var propName = JsString.from(CAUSE_PROPERTY)) {

            final var args = arena.allocate(C_POINTER);
            args.set(C_POINTER, 0, JSValueMakeString(context, jsMsg.pointer()));

            // 1. Construct a standard JS Error so JS try/catch sees a genuine Error instance
            final var jsError = JSObjectMakeError(context, 1, args, MemorySegment.NULL);

            // 2. Store the original Throwable in GenerationalArena and attach a finalized handle object
            final var handle = EXCEPTIONS.put(throwable);
            final var handleObj = JSObjectMake(context, HANDLE_CLASS_DEF, MemorySegment.ofAddress(handle));

            // 3. Attach as a non-enumerable, read-only property (invisible to Object.keys / for..in / JSON.stringify)
            JSObjectSetProperty(
                    context,
                    jsError,
                    propName.pointer(),
                    handleObj,
                    kJSPropertyAttributeDontEnum() | kJSPropertyAttributeReadOnly(),
                    MemorySegment.NULL
            );

            return jsError;
        }
    }

    /**
     * Converts an uncaught JSC exception value into either the original host Throwable
     * or a ScriptException, weaving JavaScript stack frames into its StackTraceElement[].
     */
    public static void throwJavaException(final MemorySegment context, final MemorySegment exceptionVal) {
        if (exceptionVal != null
                && !exceptionVal.equals(MemorySegment.NULL)
                && JSValueIsObject(context, exceptionVal)) {
            final var errObj = JSValueToObject(context, exceptionVal, MemorySegment.NULL);
            if (!errObj.equals(MemorySegment.NULL)) {
                final var jsStack = extractJsStack(context, errObj);
                final var hostCause = extractCause(context, errObj);

                if (hostCause.isPresent()) {
                    final var cause = hostCause.get();
                    jsStack.ifPresent(stack -> weaveJsStack(cause, stack));
                    rethrow(cause);
                }

                final var scriptEx = new ScriptException(safeValueToString(context, exceptionVal));
                jsStack.ifPresent(stack -> weaveJsStack(scriptEx, stack));
                throw scriptEx;
            }
        }

        throw new ScriptException(safeValueToString(context, exceptionVal));
    }

    public static Optional<Throwable> extractCause(final MemorySegment context, final MemorySegment errObj) {
        if (errObj == null || errObj.equals(MemorySegment.NULL)) {
            return Optional.empty();
        }

        try (final var propName = JsString.from(CAUSE_PROPERTY)) {
            if (!JSObjectHasProperty(context, errObj, propName.pointer())) {
                return Optional.empty();
            }

            final var handleVal = JSObjectGetProperty(context, errObj, propName.pointer(), MemorySegment.NULL);
            if (handleVal.equals(MemorySegment.NULL) || !JSValueIsObject(context, handleVal)) {
                return Optional.empty();
            }

            final var handleObj = JSValueToObject(context, handleVal, MemorySegment.NULL);
            final var priv = JSObjectGetPrivate(handleObj);
            if (priv.equals(MemorySegment.NULL)) {
                return Optional.empty();
            }

            return Optional.ofNullable(EXCEPTIONS.get(priv.address()));
        }
    }

    public static Optional<String> extractJsStack(final MemorySegment context, final MemorySegment errObj) {
        try (final var stackProp = JsString.from("stack")) {
            final var stackVal = JSObjectGetProperty(context, errObj, stackProp.pointer(), MemorySegment.NULL);
            if (stackVal == null
                    || stackVal.equals(MemorySegment.NULL)
                    || JSValueIsUndefined(context, stackVal)
                    || JSValueIsNull(context, stackVal)) {
                return Optional.empty();
            }
            final var stack = ValueImpl.from(ContextImpl.wrap(context), stackVal).asString();
            return stack.isBlank() ? Optional.empty() : Optional.of(stack);
        }
    }

    private static void rethrow(final Throwable throwable) {
        switch (throwable) {
            case final RuntimeException re -> throw re;
            case final Error err -> throw err;
            default -> throw new ScriptException(throwable.getMessage(), throwable);
        }
    }

    private static List<StackTraceElement> parseJsStackTrace(final String jsStack) {
        final var elements = new ArrayList<StackTraceElement>();
        for (final var rawLine : jsStack.split("\\R")) {
            final var line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }

            final var atIdx = line.indexOf('@');
            final String functionName;
            final String location;

            if (atIdx >= 0) {
                functionName = atIdx == 0 ? "<anonymous>" : line.substring(0, atIdx);
                location = line.substring(atIdx + 1);
            } else {
                functionName = "<anonymous>";
                location = line;
            }

            if ("[native code]".equals(location)) {
                elements.add(new StackTraceElement("<js>", functionName, "native", -2));
                continue;
            }

            var fileName = "<eval>";
            var lineNumber = -1;

            final var lastColon = location.lastIndexOf(':');
            if (lastColon > 0) {
                final var beforeLast = location.substring(0, lastColon);
                final var secondLastColon = beforeLast.lastIndexOf(':');
                try {
                    if (secondLastColon >= 0) {
                        lineNumber = Integer.parseInt(beforeLast.substring(secondLastColon + 1));
                        final var parsedFile = beforeLast.substring(0, secondLastColon);
                        if (!parsedFile.isEmpty()) {
                            fileName = parsedFile;
                        }
                    } else {
                        lineNumber = Integer.parseInt(location.substring(lastColon + 1));
                        if (!beforeLast.isEmpty()) {
                            fileName = beforeLast;
                        }
                    }
                } catch (final NumberFormatException ignored) {
                    fileName = location;
                }
            }

            elements.add(new StackTraceElement("<js>", functionName, fileName, lineNumber));
        }
        return elements;
    }

    private static MemorySegment constructHandleClassDef() {
        final var arena = Arena.global();
        final var classDef = JSClassDefinition.allocate(arena);

        JSClassDefinition.version(classDef, 0);
        JSClassDefinition.attributes(classDef, kJSClassAttributeNone());
        JSClassDefinition.className(classDef, arena.allocateFrom("JavaThrowableHandle"));
        JSClassDefinition.finalize(classDef, JSObjectFinalizeCallback.allocate(HostExceptionBridge::finalizeCallback, arena));

        return JSClassCreate(classDef);
    }

    private static void finalizeCallback(final MemorySegment object) {
        final var handle = JSObjectGetPrivate(object);
        if (!handle.equals(MemorySegment.NULL)) {
            EXCEPTIONS.remove(handle.address());
        }
    }

    static void weaveJsStack(final Throwable throwable, final String jsStack) {
        final var jsFrames = parseJsStackTrace(jsStack);
        if (jsFrames.isEmpty()) {
            return;
        }

        final var javaFrames = throwable.getStackTrace();
        final var merged = new ArrayList<StackTraceElement>(javaFrames.length + jsFrames.size());

        var inserted = false;
        for (final var frame : javaFrames) {
            final var className = frame.getClassName();

            // Hide internal FFM / ProxyFactory / HostExceptionBridge frames
            if (className.startsWith("io.github.bahaa.jsc.ffm.")
                    || className.equals("io.github.bahaa.jsc.ProxyFactory")
                    || className.equals("io.github.bahaa.jsc.HostExceptionBridge")) {
                continue;
            }

            // Insert JS frames directly before the Java -> JS boundary (ContextImpl.eval)
            if (!inserted
                    && className.equals("io.github.bahaa.jsc.ContextImpl")
                    && frame.getMethodName().equals("eval")) {
                merged.addAll(jsFrames);
                inserted = true;
            }

            merged.add(frame);
        }

        if (!inserted) {
            merged.addAll(jsFrames);
        }

        throwable.setStackTrace(merged.toArray(StackTraceElement[]::new));
    }

    private static String safeValueToString(final MemorySegment context, final MemorySegment value) {
        if (value == null || value.equals(MemorySegment.NULL)) {
            return "JavaScript execution terminated";
        }
        final var strRef = JSValueToStringCopy(context, value, MemorySegment.NULL);
        if (strRef == null || strRef.equals(MemorySegment.NULL)) {
            return "JavaScript execution terminated";
        }
        try (final var jsStr = JsString.from(strRef)) {
            final var msg = jsStr.asString();
            return msg.isEmpty() ? "JavaScript execution terminated" : msg;
        }
    }
}
