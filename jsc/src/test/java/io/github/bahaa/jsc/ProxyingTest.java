package io.github.bahaa.jsc;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class ProxyingTest {

    interface CallableConstructor extends ProxyInvokable, ProxyInstantiable {
    }

    interface ClassProxy extends ProxyInstantiable, ProxyObject {
    }

    public record Person(String name, int age) {
    }

    @Test
    void hybridProxyInstantiableAndObjectSupportsStaticMembersAndInstanceOf() {
        try (final var ctx = Context.create()) {
            // Shared prototype object so `u instanceof User` works in JavaScript
            final var userProto = ctx.eval("({ greet() { return 'Hi, ' + this.name; } })");

            final var userClass = new ClassProxy() {
                @Override
                public Referenceable newInstance(final Value... args) {
                    final var name = args.length > 0 ? args[0].asString() : "Guest";
                    final var fields = new LinkedHashMap<String, Object>();
                    fields.put("name", name);
                    fields.put("role", "member");
                    return Proxies.ofMap(fields);
                }

                @Override
                public boolean hasProperty(final String key) {
                    return switch (key) {
                        case "prototype", "DEFAULT_ROLE", "guest" -> true;
                        default -> false;
                    };
                }

                @Override
                public Referenceable getProperty(final String key) {
                    return switch (key) {
                        case "prototype" -> userProto;
                        case "DEFAULT_ROLE" -> ctx.asValue("guest");
                        case "guest" -> (ProxyInvokable) _ -> newInstance(ctx.asValue("Guest"));
                        default -> null;
                    };
                }

                @Override
                public void setProperty(final String key, final Value value) {
                    throw new UnsupportedOperationException("Cannot modify static property: " + key);
                }

                @Override
                public Iterable<String> getPropertyNames() {
                    return List.of("DEFAULT_ROLE", "guest");
                }
            };

            ctx.bind("User", userClass);

            // 1. Static property & static factory method
            assertThat(ctx.eval("User.DEFAULT_ROLE").asString()).isEqualTo("guest");
            assertThat(ctx.eval("User.guest().name").asString()).isEqualTo("Guest");

            // 2. Constructor invocation via `new User(...)`
            assertThat(ctx.eval("const u = new User('Alice'); u.name + ':' + u.role").asString())
                    .isEqualTo("Alice:member");

            // 3. `instanceof User` when `Object.setPrototypeOf(instance, User.prototype)` is used
            assertThat(ctx.eval("""
                    const p = Object.setPrototypeOf(new User('Bob'), User.prototype);
                    (p instanceof User) + ':' + p.greet();
                    """).asString()).isEqualTo("true:Hi, Bob");
        }
    }



    @Test
    void shouldBindProxyObject() {
        final var props = new HashMap<String, Object>();

        props.put("url", "http://localhost:8080");

        try (final var context = Context.create()) {

            context.bind("config", new ProxyObject() {
                @Override
                public boolean hasProperty(final String key) {
                    return props.containsKey(key);
                }

                @Override
                public Referenceable getProperty(final String key) {
                    return context.asValue(props.get(key));
                }

                @Override
                public void setProperty(final String key, final Value value) {
                    props.put(key, value);
                }

                @Override
                public Iterable<String> getPropertyNames() {
                    return props.keySet();
                }
            });

            final var value = context.eval("config !== null");

            assertThat(value.asBoolean())
                    .isTrue();

            final var url = context.eval("config.url");
            assertThat(url.isString())
                    .isTrue();
            assertThat(url.asString())
                    .isEqualTo("http://localhost:8080");

            context.eval("config.enabled = true");

            assertThat(props.get("enabled"))
                    .isInstanceOf(Value.class)
                    .asInstanceOf(InstanceOfAssertFactories.type(Value.class))
                    .satisfies(it -> assertThat(it.asBoolean()).isTrue());

            final var enabledKey = context.eval("Object.keys(config)[1]");

            assertThat(enabledKey.asString())
                    .isEqualTo("enabled");
        }
    }

    @Test
    void shouldBindProxyArray() {
        final var colors = new ArrayList<String>();
        colors.add("red");

        try (final var context = Context.create()) {
            context.bind("colors", new ProxyArray() {
                @Override
                public long size() {
                    return colors.size();
                }

                @Override
                public Referenceable get(final long index) {
                    return context.asValue(colors.get((int) index));
                }
            });

            final var red = context.eval("colors[0]");

            assertThat(red.asString())
                    .isEqualTo("red");
        }
    }

    @Test
    void shouldBindProxyInvokable() {
        try (final var context = Context.create()) {
            context.bind("add", (ProxyInvokable) arguments -> {
                final int a = arguments[0].asInt();
                final int b = arguments[1].asInt();
                return context.asValue(a + b);
            });

            final var result = context.eval("add(1900, 84);");

            assertThat(result.asInt())
                    .isEqualTo(1984);
        }
    }

    @Test
    void shouldWeaveJsFramesIntoHostExceptionStackTrace() {
        try (final var context = Context.create()) {
            context.bind("service", (ProxyInvokable) args -> {
                throw new IllegalStateException("Database connection failed");
            });

            final var script = """
                    function innerFn() {
                        return service();
                    }
                    function outerFn() {
                        return innerFn();
                    }
                    outerFn();
                    """;

            assertThatThrownBy(() -> context.eval(script, "app.js"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Database connection failed")
                    .satisfies(ex -> assertThat(ex.getStackTrace())
                            .anyMatch(f -> f.getClassName().equals("<js>")
                                    && f.getMethodName().equals("innerFn")
                                    && "app.js".equals(f.getFileName())
                                    && f.getLineNumber() == 2)
                            .anyMatch(f -> f.getClassName().equals("<js>")
                                    && f.getMethodName().equals("outerFn")
                                    && "app.js".equals(f.getFileName())
                                    && f.getLineNumber() == 5));
        }
    }

    @Test
    void shouldAllowJavaScriptToCatchHostException() {
        try (final var context = Context.create()) {
            context.bind("fail", (ProxyInvokable) args -> {
                throw new IllegalArgumentException("Invalid input");
            });

            final var result = context.eval("""
                    let caughtMessage = null;
                    try {
                        fail();
                    } catch (e) {
                        caughtMessage = e.message;
                    }
                    caughtMessage;
                    """, "catch-test.js");

            assertThat(result.asString()).isEqualTo("Invalid input");
        }
    }

    @Test
    void shouldIncludeSourceNameInPureJavaScriptError() {
        try (final var context = Context.create()) {
            assertThatThrownBy(() -> context.eval("""
                    function broken() {
                        return unknownVariable + 1;
                    }
                    broken();
                    """, "broken.js"))
                    .isInstanceOf(ScriptException.class)
                    .hasMessageContaining("unknownVariable")
                    .satisfies(ex -> assertThat(ex.getStackTrace())
                            .anyMatch(frame -> frame.getClassName().equals("<js>")
                                    && frame.getMethodName().equals("broken")
                                    && "broken.js".equals(frame.getFileName())
                                    && frame.getLineNumber() == 2));
        }
    }

    @Test
    void pureProxyInstantiableConstructsViaNewAndRejectsDirectCall() {
        try (final var ctx = Context.create()) {
            final ProxyInstantiable personCtor = args -> {
                final var name = args.length > 0 ? args[0].asString() : "Anonymous";
                final var age = args.length > 1 ? args[1].asInt() : 0;

                final var fields = new LinkedHashMap<String, Object>();
                fields.put("name", name);
                fields.put("age", age);
                fields.put("raw", new Person(name, age));
                return Proxies.ofMap(fields);
            };

            ctx.bind("Person", personCtor);

            // Construct with `new Person(...)`
            final var instance = ctx.eval("new Person('Alice', 30)");
            assertThat(instance.isProxy()).isTrue();
            assertThat(ctx.eval("const p = new Person('Bob', 25); p.name + ':' + p.age").asString())
                    .isEqualTo("Bob:25");
            assertThat(ctx.eval("p.raw").asObject()).isEqualTo(new Person("Bob", 25));

            // Calling a pure ProxyInstantiable without `new` throws TypeError in JS
            assertThatThrownBy(() -> ctx.eval("Person('Charlie', 40)"))
                    .isInstanceOf(ScriptException.class);
        }
    }

    @Test
    void hybridProxyInvokableAndInstantiableSupportsBothCallAndNew() {
        try (final var ctx = Context.create()) {
            final var hybrid = new CallableConstructor() {
                @Override
                public Referenceable invoke(final Value... args) {
                    // Called directly as Box(x) -> returns primitive/string representation
                    final var label = args.length > 0 ? args[0].asString() : "empty";
                    return ctx.asValue("called:" + label);
                }

                @Override
                public Referenceable newInstance(final Value... args) {
                    // Called as `new Box(x)` -> returns constructed object
                    final var label = args.length > 0 ? args[0].asString() : "empty";
                    final var map = new LinkedHashMap<String, Object>();
                    map.put("label", label);
                    return Proxies.ofMap(map);
                }
            };

            ctx.bind("Box", hybrid);

            // Direct invocation
            assertThat(ctx.eval("Box('item')").asString()).isEqualTo("called:item");

            // Constructor invocation
            assertThat(ctx.eval("new Box('item').label").asString()).isEqualTo("item");
        }
    }

    @Test
    void proxyInstantiablePropagatesJavaExceptionsAndRejectsNonObjects() {
        try (final var ctx = Context.create()) {
            final ProxyInstantiable failingCtor = args -> {
                throw new IllegalArgumentException("Invalid constructor argument");
            };
            final ProxyInstantiable primitiveCtor = args -> ctx.asValue(42);

            ctx.bind("Failing", failingCtor);
            ctx.bind("BadPrimitive", primitiveCtor);

            // Java exception propagates through HostExceptionBridge
            assertThatThrownBy(() -> ctx.eval("new Failing()"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Invalid constructor argument");

            // Returning a primitive instead of an object is rejected
            assertThatThrownBy(() -> ctx.eval("new BadPrimitive()"))
                    .isInstanceOf(ClassCastException.class);
        }
    }

    @Test
    void customProxyObjectUsesDefaultDeletePropertyImplementation() {
        try (final var ctx = Context.create()) {
            final var custom = new ProxyObject() {
                private String value = "initial";

                @Override
                public boolean hasProperty(final String key) {
                    return "value".equals(key);
                }

                @Override
                public Referenceable getProperty(final String key) {
                    return "value".equals(key) ? ctx.asValue(this.value) : null;
                }

                @Override
                public void setProperty(final String key, final Value value) {
                    if (!"value".equals(key)) {
                        throw new UnsupportedOperationException("Unknown property: " + key);
                    }
                    this.value = value.asString();
                }

                @Override
                public Iterable<String> getPropertyNames() {
                    return List.of("value");
                }
            };

            ctx.bind("custom", custom);

            // Reads and writes work
            assertThat(ctx.eval("custom.value").asString()).isEqualTo("initial");
            ctx.eval("custom.value = 'updated'");
            assertThat(ctx.eval("custom.value").asString()).isEqualTo("updated");

            // Deleting an existing property invokes default deleteProperty() and throws UnsupportedOperationException
            assertThatThrownBy(() -> ctx.eval("delete custom.value"))
                    .isInstanceOf(UnsupportedOperationException.class)
                    .hasMessage("deleteProperty() not supported on this object");

            // Deleting a non-existent property is a valid JS no-op returning true
            assertThat(ctx.eval("'use strict'; delete custom.nonExistent").asBoolean()).isTrue();
        }
    }

}
