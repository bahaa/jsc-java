package io.github.bahaa.jsc;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

public class HostAccess {
    private HostAccess() {
    }

    public enum AccessPolicy {
        ALL_PUBLIC,
        ANNOTATED_ONLY
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.FIELD, ElementType.METHOD})
    public @interface Export {
    }
}
