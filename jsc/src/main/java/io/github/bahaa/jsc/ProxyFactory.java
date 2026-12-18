package io.github.bahaa.jsc;

import io.github.bahaa.jsc.ffm.JSClassDefinition;
import io.github.bahaa.jsc.ffm.JSObjectCallAsConstructorCallback;
import io.github.bahaa.jsc.ffm.JSObjectCallAsFunctionCallback;
import io.github.bahaa.jsc.ffm.JSObjectDeletePropertyCallback;
import io.github.bahaa.jsc.ffm.JSObjectFinalizeCallback;
import io.github.bahaa.jsc.ffm.JSObjectGetPropertyCallback;
import io.github.bahaa.jsc.ffm.JSObjectGetPropertyNamesCallback;
import io.github.bahaa.jsc.ffm.JSObjectHasInstanceCallback;
import io.github.bahaa.jsc.ffm.JSObjectHasPropertyCallback;
import io.github.bahaa.jsc.ffm.JSObjectSetPropertyCallback;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import static io.github.bahaa.jsc.ffm.javascript_h.*;

enum ProxyFactory {
    ;

    private static final GenerationalArena<Proxy> PROXIES = new GenerationalArena<>();

    private static final MemorySegment OBJECT_CLASS_DEF =
            createClassDef("JavaObjectProxy", false, false);
    private static final MemorySegment FUNCTION_CLASS_DEF =
            createClassDef("JavaFunctionProxy", true, false);
    private static final MemorySegment CONSTRUCTOR_CLASS_DEF =
            createClassDef("JavaConstructorProxy", false, true);
    private static final MemorySegment FUNCTION_CONSTRUCTOR_CLASS_DEF =
            createClassDef("JavaFunctionConstructorProxy", true, true);

    public static MemorySegment make(final MemorySegment context, final Proxy proxy) {
        final var handle = PROXIES.put(proxy);
        final var privatePtr = MemorySegment.ofAddress(handle);

        final var isInvokable = proxy instanceof ProxyInvokable;
        final var isInstantiable = proxy instanceof ProxyInstantiable;

        // 1. Callable and/or Instantiable proxies get Function.prototype
        if (isInvokable || isInstantiable) {
            final var classDef = switch ((isInvokable ? 1 : 0) | (isInstantiable ? 2 : 0)) {
                case 1 -> FUNCTION_CLASS_DEF;
                case 2 -> CONSTRUCTOR_CLASS_DEF;
                case 3 -> FUNCTION_CONSTRUCTOR_CLASS_DEF;
                default -> throw new AssertionError();
            };
            final var object = JSObjectMake(context, classDef, privatePtr);
            final var prototype = prototypeFor(context, "Function");
            if (!prototype.equals(MemorySegment.NULL)) {
                JSObjectSetPrototype(context, object, prototype);
            }
            return object;
        }

        // 2. Non-invokable ProxyArray (pure ProxyArray or hybrid ProxyArray + ProxyObject)
        if (proxy instanceof ProxyArray) {
            final var object = JSObjectMake(context, OBJECT_CLASS_DEF, privatePtr);
            final var prototype = prototypeFor(context, "Array");
            if (!prototype.equals(MemorySegment.NULL)) {
                JSObjectSetPrototype(context, object, prototype);
            }
            attachArrayToJson(context, object);
            return object;
        }

        // 3. Pure ProxyObject
        return JSObjectMake(context, OBJECT_CLASS_DEF, privatePtr);
    }

    private static MemorySegment createClassDef(
            final String name,
            final boolean invokable,
            final boolean instantiable) {
        final var arena = Arena.global();
        final var classDef = JSClassDefinition.allocate(arena);

        JSClassDefinition.version(classDef, 0);
        JSClassDefinition.attributes(classDef, kJSClassAttributeNone());
        JSClassDefinition.className(classDef, arena.allocateFrom(name));
        JSClassDefinition.finalize(classDef, JSObjectFinalizeCallback.allocate(ProxyFactory::finalizeCallback, arena));
        JSClassDefinition.hasProperty(classDef, JSObjectHasPropertyCallback.allocate(ProxyFactory::hasPropertyCallback, arena));
        JSClassDefinition.getProperty(classDef, JSObjectGetPropertyCallback.allocate(ProxyFactory::getPropertyCallback, arena));
        JSClassDefinition.setProperty(classDef, JSObjectSetPropertyCallback.allocate(ProxyFactory::setPropertyCallback, arena));
        JSClassDefinition.deleteProperty(classDef,
                JSObjectDeletePropertyCallback.allocate(ProxyFactory::deletePropertyCallback, arena));
        JSClassDefinition.getPropertyNames(classDef,
                JSObjectGetPropertyNamesCallback.allocate(ProxyFactory::getPropertyNamesCallback, arena));

        if (invokable) {
            JSClassDefinition.callAsFunction(classDef,
                    JSObjectCallAsFunctionCallback.allocate(ProxyFactory::callAsFunctionCallback, arena));
        }
        if (instantiable) {
            JSClassDefinition.callAsConstructor(classDef,
                    JSObjectCallAsConstructorCallback.allocate(ProxyFactory::callAsConstructorCallback, arena));
            JSClassDefinition.hasInstance(classDef,
                    JSObjectHasInstanceCallback.allocate(ProxyFactory::hasInstanceCallback, arena));
        }

        return JSClassCreate(classDef);
    }

    private static void finalizeCallback(final MemorySegment object) {
        final var handle = JSObjectGetPrivate(object);
        if (handle != null && !handle.equals(MemorySegment.NULL)) {
            PROXIES.remove(handle.address());
        }
    }

    private static MemorySegment callAsFunctionCallback(
            final MemorySegment context,
            final MemorySegment function,
            final MemorySegment thisObject,
            final long argumentCount,
            final MemorySegment arguments,
            final MemorySegment exceptionOut) {
        final var proxy = PROXIES.get(JSObjectGetPrivate(function).address());
        if (!(proxy instanceof final ProxyInvokable invokable)) {
            return JSValueMakeUndefined(context);
        }

        return ContextImpl.inUpcall(context, () -> {
            final var activeContext = ContextImpl.current();
            try {
                final var args = readArguments(activeContext, argumentCount, arguments);
                return unwrapResult(activeContext.pointer(), invokable.invoke(args));
            } catch (final Throwable t) {
                throwJsError(activeContext.pointer(), exceptionOut, t);
                return JSValueMakeUndefined(activeContext.pointer());
            }
        });
    }

    private static MemorySegment callAsConstructorCallback(
            final MemorySegment context,
            final MemorySegment constructor,
            final long argumentCount,
            final MemorySegment arguments,
            final MemorySegment exceptionOut) {
        final var proxy = PROXIES.get(JSObjectGetPrivate(constructor).address());
        if (!(proxy instanceof final ProxyInstantiable instantiable)) {
            throwJsError(context, exceptionOut, new UnsupportedOperationException("Proxy is not instantiable"));
            return MemorySegment.NULL;
        }

        return ContextImpl.inUpcall(context, () -> {
            final var activeContext = ContextImpl.current();
            try {
                final var args = readArguments(activeContext, argumentCount, arguments);
                final var resultPtr = unwrapResult(activeContext.pointer(), instantiable.newInstance(args));
                if (!JSValueIsObject(activeContext.pointer(), resultPtr)) {
                    throw new ClassCastException("ProxyInstantiable.newInstance must return an object");
                }
                return resultPtr;
            } catch (final Throwable t) {
                throwJsError(activeContext.pointer(), exceptionOut, t);
                return MemorySegment.NULL;
            }
        });
    }

    private static boolean hasInstanceCallback(
            final MemorySegment context,
            final MemorySegment constructor,
            final MemorySegment possibleInstance,
            final MemorySegment exceptionOut) {
        if (!JSValueIsObject(context, possibleInstance)) {
            return false;
        }
        try (final var protoName = JsString.from("prototype")) {
            final var proto = JSObjectGetProperty(context, constructor, protoName.pointer(), exceptionOut);
            if (proto == null || proto.equals(MemorySegment.NULL) || !JSValueIsObject(context, proto)) {
                return false;
            }
            var current = JSObjectGetPrototype(context, possibleInstance);
            while (current != null && !current.equals(MemorySegment.NULL) && JSValueIsObject(context, current)) {
                if (JSValueIsStrictEqual(context, current, proto)) {
                    return true;
                }
                current = JSObjectGetPrototype(context, current);
            }
            return false;
        } catch (final Throwable t) {
            throwJsError(context, exceptionOut, t);
            return false;
        }
    }


    private static MemorySegment getPropertyCallback(final MemorySegment context,
                                                     final MemorySegment object,
                                                     final MemorySegment name,
                                                     final MemorySegment exceptionOut) {
        final var proxy = PROXIES.get(JSObjectGetPrivate(object).address());
        if (proxy == null) {
            return MemorySegment.NULL;
        }

        return ContextImpl.inUpcall(context, () -> {
            final var activeContext = ContextImpl.current();
            try {
                final var key = JsString.read(name);

                if (proxy instanceof final ProxyArray proxyArray) {
                    if ("length".equals(key)) {
                        return JSValueMakeNumber(activeContext.pointer(), proxyArray.size());
                    }
                    final var index = arrayIndex(key);
                    if (index >= 0) {
                        return index < proxyArray.size()
                                ? unwrapResult(activeContext.pointer(), proxyArray.get(index))
                                : JSValueMakeUndefined(activeContext.pointer());
                    }
                }

                if (proxy instanceof final ProxyObject proxyObject && proxyObject.hasProperty(key)) {
                    return unwrapResult(activeContext.pointer(), proxyObject.getProperty(key));
                }

                // Delegate non-intercepted lookups (e.g., .map, .slice, .bind, Symbol.iterator) to prototype
                return MemorySegment.NULL;
            } catch (final Throwable t) {
                throwJsError(activeContext.pointer(), exceptionOut, t);
                return JSValueMakeUndefined(activeContext.pointer());
            }
        });
    }

    private static boolean setPropertyCallback(final MemorySegment context,
                                               final MemorySegment object,
                                               final MemorySegment name,
                                               final MemorySegment value,
                                               final MemorySegment exceptionOut) {
        final var proxy = PROXIES.get(JSObjectGetPrivate(object).address());
        if (proxy == null) {
            return false;
        }

        return ContextImpl.inUpcall(context, () -> {
            final var activeContext = ContextImpl.current();
            try {
                final var key = JsString.read(name);
                final var wrappedValue = ValueImpl.from(activeContext, value);

                if (proxy instanceof final ProxyArray proxyArray) {
                    final var index = arrayIndex(key);
                    if (index >= 0) {
                        proxyArray.set(index, wrappedValue);
                        return true;
                    }
                }

                if (proxy instanceof final ProxyObject obj) {
                    obj.setProperty(key, wrappedValue);
                    return true;
                }

                return false;
            } catch (final Throwable t) {
                throwJsError(activeContext.pointer(), exceptionOut, t);
                return false;
            }
        });
    }

    private static boolean hasPropertyCallback(final MemorySegment context,
                                               final MemorySegment object,
                                               final MemorySegment name) {
        final var proxy = PROXIES.get(JSObjectGetPrivate(object).address());
        if (proxy == null) {
            return false;
        }

        final var key = JsString.read(name);

        if (proxy instanceof final ProxyArray proxyArray) {
            if ("length".equals(key)) {
                return true;
            }
            final var index = arrayIndex(key);
            if (index >= 0) {
                return index < proxyArray.size();
            }
        }

        if (proxy instanceof final ProxyObject proxyObject) {
            return proxyObject.hasProperty(key);
        }

        return false;
    }

    private static boolean deletePropertyCallback(
            final MemorySegment context,
            final MemorySegment object,
            final MemorySegment name,
            final MemorySegment exceptionOut) {
        final var proxy = PROXIES.get(JSObjectGetPrivate(object).address());
        if (proxy == null) {
            return false;
        }

        return ContextImpl.inUpcall(context, () -> {
            final var activeContext = ContextImpl.current();
            try {
                final var key = JsString.read(name);

                if (proxy instanceof final ProxyArray arr) {
                    final var index = arrayIndex(key);
                    if (index >= 0) {
                        if (index >= arr.size()) {
                            return true;
                        }
                        return arr.remove(index);
                    }
                }

                if (proxy instanceof final ProxyObject obj) {
                    if (!obj.hasProperty(key)) {
                        return true;
                    }
                    return obj.deleteProperty(key);
                }

                return true;
            } catch (final Throwable t) {
                throwJsError(activeContext.pointer(), exceptionOut, t);
                return false;
            }
        });
    }


    private static Value[] readArguments(
            final ContextImpl activeContext,
            final long argumentCount,
            final MemorySegment arguments) {
        final var count = Math.toIntExact(argumentCount);
        final var args = new Value[count];
        if (count > 0 && !arguments.equals(MemorySegment.NULL)) {
            final var argArray = arguments.reinterpret(count * C_POINTER.byteSize());
            for (var i = 0; i < count; i++) {
                final var argPtr = argArray.getAtIndex(C_POINTER, i);
                args[i] = ValueImpl.from(activeContext, argPtr);
            }
        }
        return args;
    }

    private static void getPropertyNamesCallback(final MemorySegment context,
                                                 final MemorySegment object,
                                                 final MemorySegment accumulator) {
        final var proxy = PROXIES.get(JSObjectGetPrivate(object).address());
        if (proxy == null) {
            return;
        }

        if (proxy instanceof final ProxyArray proxyArray) {
            for (long i = 0; i < proxyArray.size(); i++) {
                try (final var jsIndex = JsString.from(Long.toString(i))) {
                    JSPropertyNameAccumulatorAddName(accumulator, jsIndex.pointer());
                }
            }
        }

        if (proxy instanceof final ProxyObject proxyObject) {
            final var keys = proxyObject.getPropertyNames();
            if (keys != null) {
                for (final var key : keys) {
                    if (key != null) {
                        try (final var jsKey = JsString.from(key)) {
                            JSPropertyNameAccumulatorAddName(accumulator, jsKey.pointer());
                        }
                    }
                }
            }
        }
    }

    static boolean isProxy(final MemorySegment context, final MemorySegment value) {
        if (value == null || value.equals(MemorySegment.NULL)) {
            return false;
        }
        return JSValueIsObjectOfClass(context, value, OBJECT_CLASS_DEF)
                || JSValueIsObjectOfClass(context, value, FUNCTION_CLASS_DEF)
                || JSValueIsObjectOfClass(context, value, CONSTRUCTOR_CLASS_DEF)
                || JSValueIsObjectOfClass(context, value, FUNCTION_CONSTRUCTOR_CLASS_DEF);
    }

    static Proxy getProxy(final MemorySegment context, final MemorySegment value) {
        if (!isProxy(context, value)) {
            throw new ClassCastException("Value is not a proxy");
        }
        final var privateObject = JSObjectGetPrivate(value);
        if (privateObject == null || privateObject.equals(MemorySegment.NULL)) {
            throw new IllegalStateException("Proxy object has a null private pointer");
        }
        final var proxy = PROXIES.get(privateObject.address());
        if (proxy == null) {
            throw new IllegalStateException("Proxy handle is stale or already finalized");
        }
        return proxy;
    }

    private static void throwJsError(
            final MemorySegment context,
            final MemorySegment exceptionOut,
            final Throwable throwable) {
        if (exceptionOut != null && !exceptionOut.equals(MemorySegment.NULL)) {
            exceptionOut.set(C_POINTER, 0, HostExceptionBridge.makeJsError(context, throwable));
        }
    }

    private static MemorySegment unwrapResult(final MemorySegment context, final Referenceable result) {
        if (result == null) {
            return JSValueMakeUndefined(context);
        }
        return switch (result) {
            case final Value value -> {
                final var impl = (ValueImpl) value;
                if (!JSContextGetGroup(impl.context()).equals(JSContextGetGroup(context))) {
                    throw new IllegalArgumentException("Cannot return a Value from a different Context");
                }
                yield impl.pointer();
            }
            case final Proxy nested -> make(context, nested);
        };
    }

    private static MemorySegment prototypeFor(final MemorySegment context, final String type) {
        try (final var ctorName = JsString.from(type);
             final var protoName = JsString.from("prototype")) {
            final var global = JSContextGetGlobalObject(context);
            final var ctorVal = JSObjectGetProperty(context, global, ctorName.pointer(), MemorySegment.NULL);
            if (ctorVal.equals(MemorySegment.NULL) || !JSValueIsObject(context, ctorVal)) {
                return MemorySegment.NULL;
            }
            final var ctorObj = JSValueToObject(context, ctorVal, MemorySegment.NULL);
            return JSObjectGetProperty(context, ctorObj, protoName.pointer(), MemorySegment.NULL);
        }
    }

    private static long arrayIndex(final String key) {
        if (key.isEmpty() ||
                // "0" is 0, but "00" is not, "1" is 1, but "01" is not.
                (key.length() > 1 && key.charAt(0) == '0')) {
            return -1;
        }

        for (var i = 0; i < key.length(); i++) {
            final var c = key.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
        }

        try {
            final var idx = Long.parseLong(key);
            // Max JS array index is 2^32 - 2
            return (idx >= 0 && idx <= 0xFFFFFFFEL) ? idx : -1;
        } catch (final NumberFormatException e) {
            return -1;
        }
    }

    private static void attachArrayToJson(final MemorySegment context, final MemorySegment arrayProxyObj) {
        try (final var arena = Arena.ofConfined();
             final var fnName = JsString.from("toJSON");
             final var fnBody = JsString.from("return Array.from(this);")) {
            final var exceptionOut = arena.allocate(C_POINTER);

            final var toJsonFn = JSObjectMakeFunction(
                    context,
                    fnName.pointer(),
                    0,
                    MemorySegment.NULL,
                    fnBody.pointer(),
                    MemorySegment.NULL,
                    1,
                    exceptionOut
            );
            ContextImpl.current().checkException(exceptionOut);

            JSObjectSetProperty(
                    context,
                    arrayProxyObj,
                    fnName.pointer(),
                    toJsonFn,
                    kJSPropertyAttributeDontEnum(),
                    exceptionOut
            );
            ContextImpl.current().checkException(exceptionOut);
        }
    }
}
