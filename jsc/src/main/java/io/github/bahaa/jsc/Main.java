package io.github.bahaa.jsc;

final class Main {

    void main() {
        try (final var context = Context.create()) {
            final var result = context.eval("""
                    `Hello from JSC @ ${new Date().toLocaleString()}`
                    """);
            IO.println(result.asString());
        }
    }
}
