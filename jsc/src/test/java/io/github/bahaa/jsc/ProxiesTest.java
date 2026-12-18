package io.github.bahaa.jsc;

import org.junit.jupiter.api.Test;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProxiesTest {

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.FIELD, ElementType.METHOD})
    public @interface CustomExport {
    }

    @SuppressWarnings("ClassCanBeRecord")
    public static final class SecretToken {
        private final String id;

        SecretToken(final String id) {
            this.id = id;
        }

        public String id() {
            return this.id;
        }
    }

    public record Address(String city, String country) {
    }

    public record UserProfile(String name, int age, Address address, List<String> roles, String nickname) {
    }

    public static class Greeter {
        public final String id;
        public String greeting = "Hello";
        public int callCount = 0;

        public Greeter(final String id) {
            this.id = id;
        }

        public String greet(final String name) {
            this.callCount++;
            return this.greeting + ", " + name + "!";
        }

        public String greet(final String name, final int times) {
            this.callCount++;
            return (this.greeting + ", " + name + "! ").repeat(times).trim();
        }

        public String describe(final int value) {
            return "int:" + value;
        }

        public String describe(final double value) {
            return "double:" + value;
        }

        public String describe(final String value) {
            return "string:" + value;
        }

        public void reset() {
            this.greeting = "Hello";
            this.callCount = 0;
        }

        public void failWith(final String message) {
            throw new IllegalStateException(message);
        }
    }

    public record Item(String sku, int qty) {
    }

    public static class OrderService {
        public Item createItem(final String sku, final int qty) {
            return new Item(sku, qty);
        }

        public List<String> extractSkus(final List<Item> items) {
            return items.stream().map(Item::sku).toList();
        }

        public Map<String, Object> summarize(final Item item, final Map<String, Object> meta, final SecretToken token) {
            final var result = new LinkedHashMap<String, Object>();
            result.put("sku", item.sku());
            result.put("qty", item.qty());
            result.put("region", meta.get("region"));
            result.put("tokenId", token.id());
            return result;
        }
    }

    public static class RawValueService {
        public String describeValue(final Value value) {
            if (value == null) {
                return "null";
            }
            return value.asString();
        }

        public String describePair(final Value first, final Value second) {
            return first.asString() + "|" + second.asString();
        }
    }

    public static class RestrictedService {
        @HostAccess.Export
        public String exportedField = "visible";

        public String internalField = "hidden";

        @CustomExport
        public String customField = "custom-visible";

        @HostAccess.Export
        public String allowedAction(final String input) {
            return "allowed:" + input;
        }

        // Unannotated overload of the same method name — should NOT be accessible under ANNOTATED_ONLY
        public String allowedAction(final String input, final int secretFlag) {
            return "secret:" + input + ":" + secretFlag;
        }

        public String internalAction() {
            return "should-not-run";
        }

        @CustomExport
        public int customCompute(final int a, final int b) {
            return a + b;
        }
    }

    @Test
    void opaqueProxyHidesPropertiesAndBlocksMutation() {
        try (final var ctx = Context.create()) {
            final var secret = new SecretToken("animal farm");
            ctx.bind("token", Proxies.ofOpaque(secret));

            // Property reads evaluate to undefined, key enumeration is empty
            assertThat(ctx.eval("token.id === undefined").asBoolean()).isTrue();
            assertThat(ctx.eval("'id' in token").asBoolean()).isFalse();
            assertThat(ctx.eval("Object.keys(token).length").asInt()).isZero();

            // Writing properties throws in strict mode
            assertThatThrownBy(() -> ctx.eval("'use strict'; token.id = 'hacked'"))
                    .isInstanceOf(UnsupportedOperationException.class);

            // Round-trip back to Java unwraps the original object
            final var returned = ctx.eval("token");
            assertThat(returned.isProxy()).isTrue();
            assertThat(returned.asObject()).isSameAs(secret);
        }
    }

    @Test
    void opaqueProxyRejectsNull() {
        assertThatThrownBy(() -> Proxies.ofOpaque(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void listProxyReadsAndMutatesElements() {
        try (final var ctx = Context.create()) {
            final var items = new ArrayList<>(List.of("a", "b", "c"));
            ctx.bind("items", Proxies.ofList(items));

            // Read size and indexed elements
            assertThat(ctx.eval("items.length").asInt()).isEqualTo(3);
            assertThat(ctx.eval("items[1]").asString()).isEqualTo("b");

            // Replace element at existing index
            ctx.eval("items[0] = 'x'");
            assertThat(items).containsExactly("x", "b", "c");

            // Append element via push / index == size
            ctx.eval("items.push('d')");
            assertThat(items).containsExactly("x", "b", "c", "d");

            // Delete element at index
            ctx.eval("delete items[1]");
            assertThat(items).containsExactly("x", "c", "d");
        }
    }

    @Test
    void listProxyHandlesNullElementsAndUnwrapsProxies() {
        try (final var ctx = Context.create()) {
            final var secret = new SecretToken("xyz");
            final var items = new ArrayList<Object>(Arrays.asList("first", null, "last"));
            ctx.bind("items", Proxies.ofList(items));
            ctx.bind("secret", Proxies.ofOpaque(secret));

            // Reading null returns JS null; deleting null element succeeds
            assertThat(ctx.eval("items[1] === null").asBoolean()).isTrue();
            assertThat(ctx.eval("delete items[1]").asBoolean()).isTrue();
            assertThat(items).containsExactly("first", "last");

            // Assigning an OpaqueProxy stores the unwrapped Java object in the List
            ctx.eval("items[1] = secret");
            assertThat(items.get(1)).isSameAs(secret);
        }
    }

    @Test
    void listProxyThrowsOnUnmodifiableListMutation() {
        try (final var ctx = Context.create()) {
            ctx.bind("items", Proxies.ofList(List.of(1, 2, 3)));

            assertThat(ctx.eval("items[0]").asInt()).isEqualTo(1);
            assertThatThrownBy(() -> ctx.eval("items[0] = 99"))
                    .isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Test
    void listProxySupportsIterationAndArrayMethods() {
        try (final var ctx = Context.create()) {
            final var numbers = new ArrayList<>(List.of(1, 2, 3, 4, 5));
            ctx.bind("numbers", Proxies.ofList(numbers));

            // for..of iteration (uses Symbol.iterator & length/indexed access)
            final var sum = ctx.eval("""
                    let total = 0;
                    for (const n of numbers) {
                        total += n;
                    }
                    total;
                    """).asInt();
            assertThat(sum).isEqualTo(15);

            // Array.prototype.map
            final var doubled = ctx.eval("numbers.map(n => n * 2).join(',')").asString();
            assertThat(doubled).isEqualTo("2,4,6,8,10");

            // Array.prototype.filter
            final var evens = ctx.eval("numbers.filter(n => n % 2 === 0).join(',')").asString();
            assertThat(evens).isEqualTo("2,4");

            // Array.from and spread operator
            final var copied = ctx.eval("Array.from(numbers, n => n + 10).join(',')").asString();
            assertThat(copied).isEqualTo("11,12,13,14,15");

            final var spreadLength = ctx.eval("[...numbers].length").asInt();
            assertThat(spreadLength).isEqualTo(5);
        }
    }

    @Test
    void listProxyHandlesEmptyListIteration() {
        try (final var ctx = Context.create()) {
            ctx.bind("empty", Proxies.ofList(List.of()));

            assertThat(ctx.eval("Array.from(empty).length").asInt()).isZero();
            assertThat(ctx.eval("empty.map(x => x).length").asInt()).isZero();
            assertThat(ctx.eval("""
                    let count = 0;
                    for (const _ of empty) {
                        count++;
                    }
                    count;
                    """).asInt()).isZero();
        }
    }

    @Test
    void mapProxyReadsAndMutatesEntries() {
        try (final var ctx = Context.create()) {
            final var map = new LinkedHashMap<String, Object>();
            map.put("name", "Alice");
            map.put("age", 30);
            ctx.bind("user", Proxies.ofMap(map));

            // Property reads and 'in' operator
            assertThat(ctx.eval("user.name").asString()).isEqualTo("Alice");
            assertThat(ctx.eval("user['age']").asInt()).isEqualTo(30);
            assertThat(ctx.eval("user.missing === undefined").asBoolean()).isTrue();
            assertThat(ctx.eval("'name' in user").asBoolean()).isTrue();
            assertThat(ctx.eval("'missing' in user").asBoolean()).isFalse();

            // Key enumeration (Object.keys / Object.entries)
            assertThat(ctx.eval("Object.keys(user).join(',')").asString()).isEqualTo("name,age");

            // Property writes and additions
            ctx.eval("user.age = 31; user.active = true;");
            assertThat(map).containsEntry("age", 31);
            assertThat(map).containsEntry("active", true);

            // Property deletion
            assertThat(ctx.eval("delete user.name").asBoolean()).isTrue();
            assertThat(ctx.eval("delete user.nonExistent").asBoolean()).isTrue();
            assertThat(map).doesNotContainKey("name");
        }
    }

    @Test
    void mapProxyHandlesNullValuesAndUnwrapsProxies() {
        try (final var ctx = Context.create()) {
            final var secret = new SecretToken("map-secret");
            final var map = new HashMap<String, Object>();
            map.put("nullable", null);
            ctx.bind("data", Proxies.ofMap(map));
            ctx.bind("secret", Proxies.ofOpaque(secret));

            // Key with null value exists ('in' is true) and evaluates to JS null (not undefined)
            assertThat(ctx.eval("'nullable' in data").asBoolean()).isTrue();
            assertThat(ctx.eval("data.nullable === null").asBoolean()).isTrue();
            assertThat(ctx.eval("data.nullable === undefined").asBoolean()).isFalse();

            // Deleting a key with a null value succeeds and returns true
            assertThat(ctx.eval("delete data.nullable").asBoolean()).isTrue();
            assertThat(map).doesNotContainKey("nullable");

            // Assigning a Proxy stores the unwrapped Java object in the Map
            ctx.eval("data.token = secret");
            assertThat(map.get("token")).isSameAs(secret);

            // Round-trip unwrapping of the MapProxy itself
            assertThat(ctx.eval("data").asObject()).isSameAs(map);
        }
    }

    @Test
    void mapProxyThrowsOnUnmodifiableMapMutation() {
        try (final var ctx = Context.create()) {
            ctx.bind("config", Proxies.ofMap(Map.of("env", "prod")));

            assertThat(ctx.eval("config.env").asString()).isEqualTo("prod");
            assertThatThrownBy(() -> ctx.eval("config.env = 'dev'"))
                    .isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> ctx.eval("delete config.env"))
                    .isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Test
    void mapProxyRejectsNull() {
        assertThatThrownBy(() -> Proxies.ofMap(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void nestedMapAndListProxiesSupportDeepReadsAndMutations() {
        try (final var ctx = Context.create()) {
            final var tags = new ArrayList<>(List.of("java", "ffm"));
            final var profile = new LinkedHashMap<String, Object>();
            profile.put("role", "admin");
            profile.put("tags", Proxies.ofList(tags));

            final var users = new ArrayList<Object>();
            users.add(Proxies.ofMap(profile));

            final var root = new LinkedHashMap<String, Object>();
            root.put("users", Proxies.ofList(users));

            ctx.bind("root", Proxies.ofMap(root));

            // Deep property & index reads
            assertThat(ctx.eval("root.users[0].role").asString()).isEqualTo("admin");
            assertThat(ctx.eval("root.users[0].tags[1]").asString()).isEqualTo("ffm");
            assertThat(ctx.eval("root.users[0].tags.join(',')").asString()).isEqualTo("java,ffm");

            // Mutate nested ListProxy inside MapProxy
            ctx.eval("root.users[0].tags.push('jsc')");
            assertThat(tags).containsExactly("java", "ffm", "jsc");

            // Mutate nested MapProxy inside ListProxy
            ctx.eval("root.users[0].role = 'owner'");
            assertThat(profile).containsEntry("role", "owner");
        }
    }

    @Test
    void nestedProxiesUnwrapCleanlyWhenReassigned() {
        try (final var ctx = Context.create()) {
            final var secret = new SecretToken("nested-token");
            final var innerList = new ArrayList<Object>();
            final var outerMap = new LinkedHashMap<String, Object>();

            ctx.bind("outer", Proxies.ofMap(outerMap));
            ctx.bind("list", Proxies.ofList(innerList));
            ctx.bind("secret", Proxies.ofOpaque(secret));

            // Store a ListProxy inside a MapProxy, and an OpaqueProxy inside that ListProxy
            ctx.eval("""
                    outer.items = list;
                    outer.items.push(secret);
                    """);

            // HostObjectWrapper unwrapping stores the underlying Java List and SecretToken
            assertThat(outerMap.get("items")).isSameAs(innerList);
            assertThat(innerList).containsExactly(secret);
            assertThat(ctx.eval("outer.items[0]").asObject()).isSameAs(secret);
        }
    }

    @Test
    void jsonStringifySerializesNestedMapAndListProxies() {
        try (final var ctx = Context.create()) {
            final var profile = new LinkedHashMap<String, Object>();
            profile.put("name", "Alice");
            profile.put("age", 30);
            profile.put("active", true);
            profile.put("nickname", null);
            profile.put("tags", List.of("java", "ffm"));
            profile.put("secret", new SecretToken("hidden-id"));

            final var root = new LinkedHashMap<String, Object>();
            root.put("users", List.of(profile));

            ctx.bind("root", Proxies.ofMap(root));

            final var json = ctx.eval("JSON.stringify(root)").asString();
            assertThat(json).isEqualTo(
                    """
                            {"users":[{"name":"Alice","age":30,"active":true,"nickname":null,"tags":["java","ffm"],"secret":{}}]}\
                            """
            );
        }
    }

    @Test
    void recordProxyExposesComponentsAsReadOnlyProperties() {
        try (final var ctx = Context.create()) {
            final var profile = new UserProfile(
                    "Alice",
                    30,
                    new Address("Cairo", "Egypt"),
                    List.of("admin", "editor"),
                    null
            );

            ctx.bind("profile", Proxies.ofRecord(profile));

            // Top-level component reads
            assertThat(ctx.eval("profile.name").asString()).isEqualTo("Alice");
            assertThat(ctx.eval("profile.age").asInt()).isEqualTo(30);
            assertThat(ctx.eval("profile.nickname === null").asBoolean()).isTrue();
            assertThat(ctx.eval("profile.missing === undefined").asBoolean()).isTrue();

            // 'in' operator and Object.keys (preserves record component declaration order)
            assertThat(ctx.eval("'name' in profile").asBoolean()).isTrue();
            assertThat(ctx.eval("'nickname' in profile").asBoolean()).isTrue();
            assertThat(ctx.eval("'missing' in profile").asBoolean()).isFalse();
            assertThat(ctx.eval("Object.keys(profile).join(',')").asString().split(","))
                    .containsExactlyInAnyOrder("name", "age", "address", "roles", "nickname");

            // Nested record and list components
            assertThat(ctx.eval("profile.address.city").asString()).isEqualTo("Cairo");
            assertThat(ctx.eval("profile.address.country").asString()).isEqualTo("Egypt");
            assertThat(ctx.eval("profile.roles[1]").asString()).isEqualTo("editor");

            // JSON.stringify serialization across nested records and lists
            final var json = ctx.eval("JSON.stringify(profile)").asString();
            assertThat(json).contains(
                    "\"name\":\"Alice\"",
                    "\"age\":30",
                    "\"nickname\":null",
                    "\"roles\":[\"admin\",\"editor\"]",
                    "\"city\":\"Cairo\"",
                    "\"country\":\"Egypt\""
            );

            // Round-trip back to Java unwraps the exact Record instance
            final var returned = ctx.eval("profile");
            assertThat(returned.isProxy()).isTrue();
            assertThat(returned.asObject()).isSameAs(profile);
        }
    }

    @Test
    void recordProxyBlocksPropertyWritesAndDeletions() {
        try (final var ctx = Context.create()) {
            ctx.bind("addr", Proxies.ofRecord(new Address("Cairo", "Egypt")));

            // Setting an existing component throws UnsupportedOperationException
            assertThatThrownBy(() -> ctx.eval("addr.city = 'Alexandria'"))
                    .isInstanceOf(UnsupportedOperationException.class)
                    .hasMessage("Cannot set property 'city' on read-only record proxy.");

            // Adding a new property throws UnsupportedOperationException
            assertThatThrownBy(() -> ctx.eval("addr.zip = '11835'"))
                    .isInstanceOf(UnsupportedOperationException.class)
                    .hasMessage("Cannot set property 'zip' on read-only record proxy.");

            // Deleting a component throws UnsupportedOperationException
            assertThatThrownBy(() -> ctx.eval("delete addr.city"))
                    .isInstanceOf(UnsupportedOperationException.class)
                    .hasMessage("Cannot delete property 'city' on read-only record proxy.");
        }
    }

    @Test
    void recordProxyRejectsNull() {
        assertThatThrownBy(() -> Proxies.ofRecord(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void objectProxyReadsAndMutatesPublicFields() {
        try (final var ctx = Context.create()) {
            final var greeter = new Greeter("g-1");
            ctx.bind("greeter", Proxies.ofObject(greeter));

            // Read mutable and final fields
            assertThat(ctx.eval("greeter.id").asString()).isEqualTo("g-1");
            assertThat(ctx.eval("greeter.greeting").asString()).isEqualTo("Hello");

            // Mutate non-final public field
            ctx.eval("greeter.greeting = 'Hi'");
            assertThat(greeter.greeting).isEqualTo("Hi");

            // Mutating a final field throws UnsupportedOperationException
            assertThatThrownBy(() -> ctx.eval("greeter.id = 'g-2'"))
                    .isInstanceOf(UnsupportedOperationException.class)
                    .hasMessage("Cannot modify final field 'id' on Greeter");

            // Setting an unknown property throws UnsupportedOperationException
            assertThatThrownBy(() -> ctx.eval("greeter.unknown = 123"))
                    .isInstanceOf(UnsupportedOperationException.class);

            // Deleting a field throws UnsupportedOperationException
            assertThatThrownBy(() -> ctx.eval("delete greeter.greeting"))
                    .isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Test
    void objectProxyInvokesMethodsOverloadsAndVoidReturns() {
        try (final var ctx = Context.create()) {
            final var greeter = new Greeter("g-2");
            ctx.bind("greeter", Proxies.ofObject(greeter));

            // Method call + side effects on fields
            assertThat(ctx.eval("greeter.greet('Alice')").asString()).isEqualTo("Hello, Alice!");
            assertThat(greeter.callCount).isEqualTo(1);

            // Arity-based overload resolution
            assertThat(ctx.eval("greeter.greet('Bob', 2)").asString()).isEqualTo("Hello, Bob! Hello, Bob!");
            assertThat(greeter.callCount).isEqualTo(2);

            // Specificity-based overload resolution (int vs double vs String)
            assertThat(ctx.eval("greeter.describe(42)").asString()).isEqualTo("int:42");
            assertThat(ctx.eval("greeter.describe(3.14)").asString()).isEqualTo("double:3.14");
            assertThat(ctx.eval("greeter.describe('abc')").asString()).isEqualTo("string:abc");

            // Void return evaluates to undefined in JS
            assertThat(ctx.eval("greeter.reset() === undefined").asBoolean()).isTrue();
            assertThat(greeter.callCount).isZero();
        }
    }

    @Test
    void objectProxyPropagatesExceptionsBlocksReflectiveHazardsAndUnwraps() {
        try (final var ctx = Context.create()) {
            final var greeter = new Greeter("g-3");
            ctx.bind("greeter", Proxies.ofObject(greeter));

            // Exception thrown inside Java method propagates cleanly
            assertThatThrownBy(() -> ctx.eval("greeter.failWith('boom')"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("boom");

            // Mismatched overload arguments throw IllegalArgumentException
            assertThatThrownBy(() -> ctx.eval("greeter.greet(1, 2, 3)"))
                    .isInstanceOf(IllegalArgumentException.class);

            // Blocked Object methods (getClass, wait, notify) are not exposed
            assertThat(ctx.eval("'getClass' in greeter").asBoolean()).isFalse();
            assertThat(ctx.eval("greeter.getClass === undefined").asBoolean()).isTrue();

            // Object.keys includes public fields and declared methods, excluding Object.class methods
            assertThat(ctx.eval("Object.keys(greeter).join(',')").asString().split(","))
                    .containsExactlyInAnyOrder("id", "greeting", "callCount", "greet", "describe", "reset", "failWith");

            // Unwraps back to the original Java instance
            assertThat(ctx.eval("greeter").asObject()).isSameAs(greeter);
        }
    }

    @Test
    void objectProxyRejectsNull() {
        assertThatThrownBy(() -> Proxies.ofObject(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void objectProxyAcceptsAndReturnsCollectionsRecordsAndWrappedObjects() {
        try (final var ctx = Context.create()) {
            final var service = new OrderService();
            final var items = new ArrayList<Item>();
            final var meta = new LinkedHashMap<String, Object>();
            meta.put("region", "EMEA");
            final var token = new SecretToken("tok-999");

            ctx.bind("service", Proxies.ofObject(service));
            ctx.bind("items", Proxies.ofList(items));
            ctx.bind("meta", Proxies.ofMap(meta));
            ctx.bind("token", Proxies.ofOpaque(token));

            // 1. Method returning a Record auto-wraps as RecordProxy in JS
            assertThat(ctx.eval("const item = service.createItem('BOOK-1', 2); item.sku + ':' + item.qty").asString())
                    .isEqualTo("BOOK-1:2");

            // 2. Passing RecordProxy into ListProxy unwraps to Java Record, then passing ListProxy into method returns ListProxy
            ctx.eval("items.push(item); items.push(service.createItem('PEN-2', 5));");
            assertThat(items).containsExactly(new Item("BOOK-1", 2), new Item("PEN-2", 5));
            assertThat(ctx.eval("service.extractSkus(items).join(',')").asString())
                    .isEqualTo("BOOK-1,PEN-2");

            // 3. Passing RecordProxy + MapProxy + OpaqueProxy into method unwraps all three and returns MapProxy
            assertThat(ctx.eval("""
                    const summary = service.summarize(item, meta, token);
                    `${summary.sku}|${summary.qty}|${summary.region}|${summary.tokenId}`;
                    """).asString()).isEqualTo("BOOK-1|2|EMEA|tok-999");
        }
    }

    @Test
    void objectProxyPassesPlainJsArraysAndObjectsAsValueParameters() {
        try (final var ctx = Context.create()) {
            final var service = new RawValueService();
            ctx.bind("rawService", Proxies.ofObject(service));

            // Plain JS array ([1, 2, 3]) passed directly to a method taking `Value`
            assertThat(ctx.eval("rawService.describeValue([1, 2, 3])").asString())
                    .isEqualTo("1,2,3");

            // Plain JS object ({ a: 1 }) passed directly to a method taking `Value`
            assertThat(ctx.eval("rawService.describeValue({ a: 1 })").asString())
                    .isEqualTo("[object Object]");

            // Both passed together in one call
            assertThat(ctx.eval("rawService.describePair([1, 2, 3], { a: 1 })").asString())
                    .isEqualTo("1,2,3|[object Object]");
        }
    }

    @Test
    void objectProxyWithAnnotatedOnlyExposesOnlyHostAccessExportMembers() {
        try (final var ctx = Context.create()) {
            final var service = new RestrictedService();
            ctx.bind("service", Proxies.ofObject(service, HostAccess.AccessPolicy.ANNOTATED_ONLY));

            // Exported field and method are accessible
            assertThat(ctx.eval("service.exportedField").asString()).isEqualTo("visible");
            ctx.eval("service.exportedField = 'updated'");
            assertThat(service.exportedField).isEqualTo("updated");
            assertThat(ctx.eval("service.allowedAction('ping')").asString()).isEqualTo("allowed:ping");

            // Unannotated field and method are completely hidden
            assertThat(ctx.eval("'internalField' in service").asBoolean()).isFalse();
            assertThat(ctx.eval("service.internalField === undefined").asBoolean()).isTrue();
            assertThat(ctx.eval("'internalAction' in service").asBoolean()).isFalse();
            assertThat(ctx.eval("service.internalAction === undefined").asBoolean()).isTrue();

            // Unannotated overload is excluded even though the annotated overload is exposed
            assertThatThrownBy(() -> ctx.eval("service.allowedAction('ping', 1)"))
                    .isInstanceOf(IllegalArgumentException.class);

            // Attempting to write to an unannotated field throws UnsupportedOperationException
            assertThatThrownBy(() -> ctx.eval("service.internalField = 'hacked'"))
                    .isInstanceOf(UnsupportedOperationException.class);

            // Object.keys enumerates only @HostAccess.Export members
            assertThat(ctx.eval("Object.keys(service).join(',')").asString().split(","))
                    .containsExactlyInAnyOrder("exportedField", "allowedAction");
        }
    }

    @Test
    void objectProxyWithCustomAnnotationExposesOnlyCustomAnnotatedMembers() {
        try (final var ctx = Context.create()) {
            final var service = new RestrictedService();
            ctx.bind("service", Proxies.ofObject(service, HostAccess.AccessPolicy.ANNOTATED_ONLY, CustomExport.class));

            // Only @CustomExport members are visible
            assertThat(ctx.eval("service.customField").asString()).isEqualTo("custom-visible");
            assertThat(ctx.eval("service.customCompute(10, 20)").asInt()).isEqualTo(30);

            // @HostAccess.Export members are hidden when filtering by CustomExport
            assertThat(ctx.eval("'exportedField' in service").asBoolean()).isFalse();
            assertThat(ctx.eval("'allowedAction' in service").asBoolean()).isFalse();

            // Object.keys lists only @CustomExport members
            assertThat(ctx.eval("Object.keys(service).join(',')").asString().split(","))
                    .containsExactlyInAnyOrder("customField", "customCompute");
        }
    }

    @Test
    void objectProxyRejectsNullPolicyOrNullCustomAnnotation() {
        final var service = new RestrictedService();
        assertThatThrownBy(() -> Proxies.ofObject(service, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Proxies.ofObject(service, HostAccess.AccessPolicy.ANNOTATED_ONLY, null))
                .isInstanceOf(NullPointerException.class);
    }

}
