package io.github.bahaa.jsc.tools;

public enum Platform {
    ;

    public static OS currentOS() {
        final var osName = System.getProperty("os.name");

        if (osName == null) {
            return OS.OTHER;
        } else if (osName.startsWith("Windows")) {
            return OS.WINDOWS;
        } else if (osName.startsWith("Linux")) {
            return OS.LINUX;
        } else if (osName.startsWith("Mac")) {
            return OS.MACOS;
        } else {
            return OS.OTHER;
        }
    }

    public static Architecture currentArchitecture() {
        final var archName = System.getProperty("os.arch");
        if (archName == null) {
            return Architecture.OTHER;
        } else if (archName.startsWith("aarch64")) {
            return Architecture.AARCH64;
        } else if (archName.equals("amd64") || archName.startsWith("x86_64")) {
            return Architecture.AMD64;
        } else {
            return Architecture.OTHER;
        }
    }

    public enum OS {
        WINDOWS("windows"),
        LINUX("linux"),
        MACOS("osx"),
        OTHER(null);

        private final String id;

        OS(final String id) {
            this.id = id;
        }

        public String id() {
            return this.id;
        }
    }

    public enum Architecture {
        AARCH64("aarch_64"),
        AMD64("x86_64"),
        OTHER("unknown");

        private final String id;

        Architecture(final String id) {
            this.id = id;
        }

        public String id() {
            return this.id;
        }
    }
}
