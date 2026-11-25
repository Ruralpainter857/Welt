package org.pepsoft.worldpainter.nativeapi;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.stream.Stream;

import static org.junit.Assert.*;

/**
 * Checks that native libraries are extracted once per build, under a name derived from their content, and that the
 * copies earlier versions left in the temporary directory are removed.
 */
public class NativeLibraryExtractionTest {
    @Test
    public void identicalLibrariesAreExtractedOnceAndChecked() throws IOException {
        final Path directory = Files.createTempDirectory("native-extraction-test");
        try {
            final byte[] library = {1, 2, 3, 4, 5}, changed = {1, 2, 3, 4, 6};
            final Path first = NativeLoader.extractLibrary(library, "sample", directory);
            assertArrayEquals(library, Files.readAllBytes(first));
            final FileTime written = FileTime.fromMillis(1_000_000_000_000L);
            Files.setLastModifiedTime(first, written);
            // The same library again: the same copy, not written again
            assertEquals(first, NativeLoader.extractLibrary(library, "sample", directory));
            assertEquals(written, Files.getLastModifiedTime(first));
            // Another build: a copy of its own
            final Path second = NativeLoader.extractLibrary(changed, "sample", directory);
            assertNotEquals(first, second);
            assertArrayEquals(changed, Files.readAllBytes(second));
            // A damaged copy is replaced
            Files.write(first, new byte[] {9, 9, 9, 9, 9});
            assertEquals(first, NativeLoader.extractLibrary(library, "sample", directory));
            assertArrayEquals(library, Files.readAllBytes(first));
            try (Stream<Path> files = Files.list(directory)) {
                assertEquals("no partly written copies are left", 2, files.count());
            }
        } finally {
            delete(directory);
        }
    }

    @Test
    public void onlyTheRandomlyNamedCopiesOfEarlierVersionsAreRemoved() throws IOException {
        final Path directory = Files.createTempDirectory("native-leftovers-test");
        try {
            for (String name: new String[] {"sample-123.tmp", "sample-4567890.tmp", "sample-abc.tmp", "sample-.tmp",
                    "other-123.tmp", "sample-123.dll"}) {
                Files.write(directory.resolve(name), new byte[] {1});
            }
            assertEquals(2, NativeLoader.removeLeftovers(directory, "sample"));
            for (String kept: new String[] {"sample-abc.tmp", "sample-.tmp", "other-123.tmp", "sample-123.dll"}) {
                assertTrue(kept, Files.exists(directory.resolve(kept)));
            }
            assertFalse(Files.exists(directory.resolve("sample-123.tmp")));
        } finally {
            delete(directory);
        }
    }

    private static void delete(Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file: files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }
}
