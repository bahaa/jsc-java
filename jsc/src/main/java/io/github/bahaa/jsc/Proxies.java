package io.github.bahaa.jsc;

import java.lang.annotation.Annotation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public enum Proxies {
    ;

    private static final ClassValue<Map<String, MethodHandle>> RECORD_ACCESSORS = new ClassValue<>() {
        @Override
        protected Map<String, MethodHandle> computeValue(final Class<?> type) {
            final var lookup = MethodHandles.publicLookup();

            final var map = Arrays.stream(type.getRecordComponents()).map(component -> {
                try {
                    final var method = component.getAccessor();
                    final var handle = lookup.unreflect(method)
                            .asType(MethodType.methodType(Object.class, Object.class));
                    return Map.entry(component.getName(), handle);
                } catch (final IllegalAccessException e) {
                    throw new IllegalStateException(
                            "Cannot access record component '%s' on %s".formatted(component.getName(), type.getName()),
                            e);
                }
            }).collect(Collectors.toMap(
                    Map.Entry::getKey,
                    Map.Entry::getValue,
                    (existing, _) -> existing,
                    LinkedHashMap::new
            ));

            return Collections.unmodifiableMap(map);
        }
    };

    private static final Set<String> BLOCKED_OBJECT_METHODS =
            Set.of("getClass", "wait", "notify", "notifyAll");

    private static final ClassValue<CachedClassMembers> OBJECT_MEMBERS = new ClassValue<>() {
        @Override
        protected CachedClassMembers computeValue(final Class<?> type) {
            return new CachedClassMembers(type);
        }
    };

    public static <T> ObjectProxy<T> ofObject(final T object) {
        return ofObject(object, HostAccess.AccessPolicy.ALL_PUBLIC);
    }

    public static <T> ObjectProxy<T> ofObject(final T object, final HostAccess.AccessPolicy policy) {
        Objects.requireNonNull(object, "object");
        Objects.requireNonNull(policy, "policy");
        return switch (policy) {
            case ALL_PUBLIC -> new ObjectProxy<>(object, null);
            case ANNOTATED_ONLY -> new ObjectProxy<>(object, HostAccess.Export.class);
        };
    }

    public static <T> ObjectProxy<T> ofObject(
            final T object,
            final HostAccess.AccessPolicy policy,
            final Class<? extends Annotation> annotation) {
        Objects.requireNonNull(object, "object");
        Objects.requireNonNull(policy, "policy");
        if (policy == HostAccess.AccessPolicy.ANNOTATED_ONLY) {
            Objects.requireNonNull(annotation, "annotation");
            return new ObjectProxy<>(object, annotation);
        }
        return new ObjectProxy<>(object, null);
    }

    private static ObjectMembers computeObjectMembers(
            final Class<?> type,
            final Class<? extends Annotation> requiredAnnotation) {
        final Predicate<AnnotatedElement> annotationFilter = element ->
                requiredAnnotation == null || element.isAnnotationPresent(requiredAnnotation);

        final var fields = Arrays.stream(type.getFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers()))
                .filter(annotationFilter)
                .collect(Collectors.toUnmodifiableMap(
                        Field::getName,
                        Function.identity(),
                        (existing, _) -> existing
                ));

        final var methods = Arrays.stream(type.getMethods())
                .filter(method -> !Modifier.isStatic(method.getModifiers())
                        && !method.isBridge()
                        && !method.isSynthetic()
                        && !BLOCKED_OBJECT_METHODS.contains(method.getName()))
                .filter(annotationFilter)
                .collect(Collectors.collectingAndThen(
                        Collectors.groupingBy(
                                Method::getName,
                                LinkedHashMap::new,
                                Collectors.collectingAndThen(
                                        Collectors.toList(),
                                        list -> {
                                            list.sort(Comparator.comparingInt(
                                                    (Method m) -> specificityScore(m.getParameterTypes())).reversed());
                                            return Collections.unmodifiableList(list);
                                        }
                                )
                        ),
                        Collections::unmodifiableMap
                ));

        final var enumerableMethods = methods.entrySet().stream()
                .filter(entry -> entry.getValue().stream()
                        .anyMatch(method -> method.getDeclaringClass() != Object.class))
                .map(Map.Entry::getKey);

        final var enumerableNames = Stream.concat(fields.keySet().stream(), enumerableMethods)
                .collect(Collectors.collectingAndThen(
                        Collectors.toCollection(LinkedHashSet::new),
                        Collections::unmodifiableSet
                ));

        return new ObjectMembers(fields, methods, enumerableNames);
    }

    private static int specificityScore(final Class<?>[] params) {
        var score = 0;
        for (final var p : params) {
            if (p == boolean.class || p == Boolean.class) {
                score += 10;
            } else if (p == byte.class || p == Byte.class) {
                score += 9;
            } else if (p == short.class || p == Short.class) {
                score += 8;
            } else if (p == int.class || p == Integer.class) {
                score += 7;
            } else if (p == long.class || p == Long.class) {
                score += 6;
            } else if (p == float.class || p == Float.class) {
                score += 5;
            } else if (p == double.class || p == Double.class) {
                score += 4;
            } else if (p == String.class) {
                score += 2;
            } else if (p != Object.class) {
                score += 3;
            }
        }
        return score;
    }

    public static <T> OpaqueProxy<T> ofOpaque(final T object) {
        Objects.requireNonNull(object, "object");
        return new OpaqueProxy<>(object);
    }

    public static <T> ListProxy<T> ofList(final List<T> list) {
        Objects.requireNonNull(list, "list");
        return new ListProxy<>(list);
    }

    public static <T> MapProxy<T> ofMap(final Map<String, T> map) {
        Objects.requireNonNull(map, "map");
        return new MapProxy<>(map);
    }

    public static <T extends Record> RecordProxy<T> ofRecord(final T record) {
        Objects.requireNonNull(record, "record");
        return new RecordProxy<>(record);
    }

    private static Object[] tryConvertArguments(final Value[] args, final Class<?>[] paramTypes) {
        final var converted = new Object[args.length];
        for (var i = 0; i < args.length; i++) {
            try {
                converted[i] = convertArgument(args[i], paramTypes[i]);
            } catch (final RuntimeException e) {
                return null; // Incompatible overload; try next candidate
            }
        }
        return converted;
    }

    private static final class CachedClassMembers {
        private final Class<?> type;
        private final ConcurrentHashMap<Class<? extends Annotation>, ObjectMembers> byAnnotation =
                new ConcurrentHashMap<>();
        private volatile ObjectMembers allPublic;

        private CachedClassMembers(final Class<?> type) {
            this.type = type;
        }

        private ObjectMembers forAnnotation(final Class<? extends Annotation> annotation) {
            if (annotation == null) {
                var cached = this.allPublic;
                if (cached == null) {
                    cached = computeObjectMembers(this.type, null);
                    this.allPublic = cached;
                }
                return cached;
            }
            return this.byAnnotation.computeIfAbsent(
                    annotation,
                    ann -> computeObjectMembers(this.type, ann)
            );
        }
    }

    private static Object convertArgument(final Value value, final Class<?> targetType) {
        if (value == null) {
            if (targetType.isPrimitive()) {
                throw new IllegalArgumentException("Cannot pass null to primitive " + targetType);
            }
            return null;
        }
        if (targetType == Value.class) {
            return value;
        }

        final var raw = value.asObject();
        if (raw == null) {
            if (targetType.isPrimitive()) {
                throw new IllegalArgumentException("Cannot pass null to primitive " + targetType);
            }
            return null;
        }

        if (targetType.isInstance(raw)) {
            return raw;
        }
        if (targetType == String.class && value.isString()) {
            return value.asString();
        }
        if (targetType == boolean.class || targetType == Boolean.class) {
            return value.asBoolean();
        }
        if (targetType == int.class || targetType == Integer.class) {
            return value.asInt();
        }
        if (targetType == long.class || targetType == Long.class) {
            return value.asLong();
        }
        if (targetType == double.class || targetType == Double.class) {
            return value.asDouble();
        }
        if (targetType == float.class || targetType == Float.class) {
            return value.asFloat();
        }
        if (targetType == short.class || targetType == Short.class) {
            return value.asShort();
        }
        if (targetType == byte.class || targetType == Byte.class) {
            return value.asByte();
        }
        if (targetType == BigInteger.class) {
            return value.asBigInteger();
        }

        throw new IllegalArgumentException(
                "Cannot convert %s to %s".formatted(raw.getClass().getSimpleName(), targetType.getName()));
    }

    public interface HostObjectWrapper<T> {
        T unwrap();
    }

    public static final class ListProxy<T> implements ProxyArray, HostObjectWrapper<List<T>> {
        private final List<T> list;

        private ListProxy(final List<T> list) {
            this.list = list;
        }

        @Override
        public List<T> unwrap() {
            return this.list;
        }

        @Override
        public long size() {
            return this.list.size();
        }

        @Override
        @SuppressWarnings("resource")
        public Referenceable get(final long index) {
            return ContextImpl.current().asValueUnchecked(this.list.get(Math.toIntExact(index)));
        }

        @Override
        @SuppressWarnings("unchecked")
        public void set(final long index, final Value value) {
            final var idx = Math.toIntExact(index);
            final var element = value == null ? null : (T) value.asObject();

            if (idx == this.list.size()) {
                this.list.add(element);
            } else {
                this.list.set(idx, element);
            }
        }

        @Override
        public boolean remove(final long index) {
            this.list.remove(Math.toIntExact(index));
            return true;
        }
    }

    public static final class OpaqueProxy<T> implements ProxyObject, HostObjectWrapper<T> {
        private final T object;

        private OpaqueProxy(final T object) {
            this.object = object;
        }

        @Override
        public boolean hasProperty(final String key) {
            return false;
        }

        @Override
        public Referenceable getProperty(final String key) {
            return null;
        }

        @Override
        public void setProperty(final String key, final Value value) {
            throw new UnsupportedOperationException("Cannot set property '%s' on opaque proxy.".formatted(key));
        }

        @Override
        public boolean deleteProperty(final String key) {
            throw new UnsupportedOperationException("Cannot delete property '%s' on opaque proxy.".formatted(key));
        }

        @Override
        public Iterable<String> getPropertyNames() {
            return List.of();
        }

        @Override
        public T unwrap() {
            return this.object;
        }
    }

    public static final class MapProxy<T> implements ProxyObject, HostObjectWrapper<Map<String, T>> {
        private final Map<String, T> map;

        private MapProxy(final Map<String, T> map) {
            this.map = map;
        }

        @Override
        public Map<String, T> unwrap() {
            return this.map;
        }

        @Override
        public boolean hasProperty(final String key) {
            return key != null && this.map.containsKey(key);
        }

        @Override
        @SuppressWarnings("resource")
        public Referenceable getProperty(final String key) {
            if (key == null || !this.map.containsKey(key)) {
                return null;
            }
            return ContextImpl.current().asValueUnchecked(this.map.get(key));
        }

        @Override
        @SuppressWarnings("unchecked")
        public void setProperty(final String key, final Value value) {
            Objects.requireNonNull(key, "key");
            this.map.put(key, (T) (value == null ? null : value.asObject()));
        }

        @Override
        public boolean deleteProperty(final String key) {
            if (key == null || !this.map.containsKey(key)) {
                return false;
            }
            this.map.remove(key);
            return true;
        }

        @Override
        public Iterable<String> getPropertyNames() {
            return this.map.keySet();
        }
    }

    public static final class RecordProxy<T extends Record> implements ProxyObject, HostObjectWrapper<T> {
        private final T record;
        private final Map<String, MethodHandle> accessors;

        private RecordProxy(final T record) {
            this.record = record;
            this.accessors = RECORD_ACCESSORS.get(record.getClass());
        }

        @Override
        public T unwrap() {
            return this.record;
        }

        @Override
        public boolean hasProperty(final String key) {
            return key != null && this.accessors.containsKey(key);
        }

        @Override
        @SuppressWarnings("resource")
        public Referenceable getProperty(final String key) {
            if (key == null) {
                return null;
            }
            final var handle = this.accessors.get(key);
            if (handle == null) {
                return null;
            }
            try {
                final var value = handle.invokeExact((Object) this.record);
                return ContextImpl.current().asValueUnchecked(value);
            } catch (final Throwable t) {
                if (t instanceof final RuntimeException re) {
                    throw re;
                }
                if (t instanceof final Error err) {
                    throw err;
                }
                throw new RuntimeException(t);
            }
        }

        @Override
        public void setProperty(final String key, final Value value) {
            throw new UnsupportedOperationException(
                    "Cannot set property '%s' on read-only record proxy.".formatted(key));
        }

        @Override
        public boolean deleteProperty(final String key) {
            throw new UnsupportedOperationException(
                    "Cannot delete property '%s' on read-only record proxy.".formatted(key));
        }

        @Override
        public Iterable<String> getPropertyNames() {
            return this.accessors.keySet();
        }
    }

    private record ObjectMembers(
            Map<String, Field> fields,
            Map<String, List<Method>> methods,
            Set<String> enumerableNames
    ) {
    }

    public static final class ObjectProxy<T> implements ProxyObject, HostObjectWrapper<T> {
        private final T target;
        private final ObjectMembers members;

        private ObjectProxy(final T target, final Class<? extends Annotation> annotation) {
            this.target = target;
            this.members = OBJECT_MEMBERS.get(target.getClass()).forAnnotation(annotation);
        }

        @Override
        public T unwrap() {
            return this.target;
        }

        @Override
        public boolean hasProperty(final String key) {
            return key != null && (this.members.fields().containsKey(key) || this.members.methods().containsKey(key));
        }

        @Override
        @SuppressWarnings("resource")
        public Referenceable getProperty(final String key) {
            if (key == null) {
                return null;
            }

            final var field = this.members.fields().get(key);
            if (field != null) {
                try {
                    return ContextImpl.current().asValueUnchecked(field.get(this.target));
                } catch (final IllegalAccessException e) {
                    throw new IllegalStateException("Cannot read field '%s'".formatted(key), e);
                }
            }

            final var overloads = this.members.methods().get(key);
            if (overloads != null) {
                return (ProxyInvokable) args -> invokeMethod(key, overloads, args);
            }

            return null;
        }

        @Override
        public void setProperty(final String key, final Value value) {
            Objects.requireNonNull(key, "key");
            final var field = this.members.fields().get(key);
            if (field == null) {
                throw new UnsupportedOperationException(
                        "Cannot set property '%s' on %s".formatted(key, this.target.getClass().getSimpleName()));
            }
            if (Modifier.isFinal(field.getModifiers())) {
                throw new UnsupportedOperationException(
                        "Cannot modify final field '%s' on %s".formatted(key, this.target.getClass().getSimpleName()));
            }
            try {
                final var converted = convertArgument(value, field.getType());
                field.set(this.target, converted);
            } catch (final IllegalAccessException e) {
                throw new IllegalStateException("Cannot write field '%s'".formatted(key), e);
            }
        }

        @Override
        public boolean deleteProperty(final String key) {
            throw new UnsupportedOperationException(
                    "Cannot delete property '%s' on %s".formatted(key, this.target.getClass().getSimpleName()));
        }

        @Override
        public Iterable<String> getPropertyNames() {
            return this.members.enumerableNames();
        }

        @SuppressWarnings("resource")
        private Referenceable invokeMethod(final String name, final List<Method> overloads, final Value[] args) {
            for (final var method : overloads) {
                final var paramTypes = method.getParameterTypes();
                if (paramTypes.length != args.length) {
                    continue;
                }
                final var convertedArgs = tryConvertArguments(args, paramTypes);
                if (convertedArgs != null) {
                    try {
                        final var result = method.invoke(this.target, convertedArgs);
                        return method.getReturnType() == void.class
                                ? null
                                : ContextImpl.current().asValueUnchecked(result);
                    } catch (final InvocationTargetException e) {
                        final var cause = e.getCause();
                        if (cause instanceof final RuntimeException re) {
                            throw re;
                        }
                        if (cause instanceof final Error err) {
                            throw err;
                        }
                        throw new RuntimeException(cause);
                    } catch (final IllegalAccessException e) {
                        throw new IllegalStateException("Cannot invoke method '%s'".formatted(name), e);
                    }
                }
            }
            throw new IllegalArgumentException(
                    "No matching overload for %s.%s with %d argument(s)"
                            .formatted(this.target.getClass().getSimpleName(), name, args.length));
        }
    }
}
