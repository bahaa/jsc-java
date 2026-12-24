package io.github.bahaa.jsc.tools;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

public enum LibraryLoader {
    ;

    private static final System.Logger LOGGER = System.getLogger(LibraryLoader.class.getName());

    public static void loadLibrary(final String name) {
        final var mappedName = System.mapLibraryName(name);
        final var resourcePath = generateLibraryResourcePath(mappedName);

        LOGGER.log(Level.DEBUG, "Loading library {0} from classpath...", resourcePath);

        try (final var is = LibraryLoader.class
                .getClassLoader()
                .getResourceAsStream(resourcePath)) {

            if (is == null) {
                LOGGER.log(Level.DEBUG, "Could not find {0} in classpath; falling back to system library path.", resourcePath);
                System.loadLibrary(name);
                return;
            }

            final var directory = Files.createTempDirectory(name);
            final var filePath = directory.resolve(mappedName);

            try {
                Files.copy(is, filePath, StandardCopyOption.REPLACE_EXISTING);
                System.load(filePath.toAbsolutePath().toString());
            } finally {
                if (!filePath.toFile().delete()) {
                    filePath.toFile().deleteOnExit();
                }
                if (!directory.toFile().delete()) {
                    directory.toFile().deleteOnExit();
                }
            }
        } catch (final UnsatisfiedLinkError e) {
            LOGGER.log(Level.WARNING, () -> "Could not load library " + resourcePath, e);
            throw e;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String generateLibraryResourcePath(final String mappedLibraryName) {
        return "foreign/%s-%s/%s".formatted(
                Platform.currentOS().id(),
                Platform.currentArchitecture().id(),
                mappedLibraryName
        );
    }
}
