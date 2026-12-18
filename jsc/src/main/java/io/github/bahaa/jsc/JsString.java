package io.github.bahaa.jsc;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;

import static io.github.bahaa.jsc.ffm.javascript_h.*;

class JsString extends NativeObject implements AutoCloseable {

    private JsString(final MemorySegment pointer) {
        super(pointer);
    }

    public static JsString from(final String string) {
        try (final var arena = Arena.ofConfined()) {
            final var cString = arena.allocateFrom(string);
            final var jsString = JSStringCreateWithUTF8CString(cString);
            return new JsString(jsString);
        }
    }

    public static JsString from(final MemorySegment pointer) {
        return new JsString(pointer);
    }

    public static String read(final MemorySegment pointer) {
        if (pointer.equals(MemorySegment.NULL)) {
            return "";
        }
        try (final var arena = Arena.ofConfined()) {
            final var maxBytes = JSStringGetMaximumUTF8CStringSize(pointer);
            final var buffer = arena.allocate(maxBytes);
            JSStringGetUTF8CString(pointer, buffer, maxBytes);
            return buffer.getString(0, StandardCharsets.UTF_8);
        }
    }

    public String asString() {
        return read(this.pointer());
    }

    @Override
    public void close() {
        this.cleanable.clean();
    }

    @Override
    protected ObjectCleaner cleaner() {
        return new Cleaner(this.pointer());
    }

    private static class Cleaner extends ObjectCleaner {

        protected Cleaner(final MemorySegment pointer) {
            super(pointer);
        }

        @Override
        protected void clean(final MemorySegment pointer) {
            JSStringRelease(pointer);
        }
    }
}
