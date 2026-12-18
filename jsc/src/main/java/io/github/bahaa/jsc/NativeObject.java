package io.github.bahaa.jsc;

import io.github.bahaa.jsc.tools.LibraryLoader;

import java.lang.foreign.MemorySegment;
import java.lang.ref.Cleaner;

abstract class NativeObject {

    protected static final Cleaner CLEANER = Cleaner.create();
    protected final Cleaner.Cleanable cleanable;

    private final MemorySegment pointer;

    static {
        LibraryLoader.loadLibrary("JavaScriptCore");
    }

    NativeObject(final MemorySegment pointer) {
        this.pointer = pointer;
        final var cleaner = cleaner();
        this.cleanable = cleaner != null ? CLEANER.register(this, cleaner) : null;
    }

    public MemorySegment pointer() {
        return this.pointer;
    }

    protected abstract ObjectCleaner cleaner();

    protected abstract static class ObjectCleaner implements Runnable {

        private final MemorySegment pointer;

        protected ObjectCleaner(final MemorySegment pointer) {
            this.pointer = pointer;
        }

        @Override
        public void run() {
            this.clean(this.pointer);
        }

        protected abstract void clean(MemorySegment pointer);
    }
}
