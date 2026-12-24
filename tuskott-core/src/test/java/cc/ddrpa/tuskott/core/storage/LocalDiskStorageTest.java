package cc.ddrpa.tuskott.core.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LocalDiskStorageTest {

    @Test
    void lifecycleWorksForValidResourceId(@TempDir Path tempDir) throws Exception {
        LocalDiskStorage storage = new LocalDiskStorage(Map.of("dir", tempDir.toString()));
        String id = "0123456789abcdef0123456789abcdef";

        storage.create(id);
        byte[] payload = "hello tus".getBytes(StandardCharsets.UTF_8);
        Long offset = storage.write(id, new ByteArrayInputStream(payload), 0L);
        assertEquals(payload.length, offset);

        try (InputStream in = storage.streaming(id)) {
            assertArrayEquals(payload, in.readAllBytes());
        }

        storage.remove(id);
        assertFalse(Files.exists(tempDir.resolve(id)));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", ".", "..", "../escape", "sub/file", "sub\\file", "/etc/passwd", "a\0b"})
    void rejectsTraversalAndInvalidResourceIds(String invalidId, @TempDir Path tempDir) throws Exception {
        Path storageDir = tempDir.resolve("uploads");
        Path outsideSecret = tempDir.resolve("secret.txt");
        Files.writeString(outsideSecret, "do-not-touch");

        LocalDiskStorage storage = new LocalDiskStorage(Map.of("dir", storageDir.toString()));

        assertThrows(IllegalArgumentException.class, () -> storage.create(invalidId));
        assertThrows(IllegalArgumentException.class, () ->
                storage.write(invalidId, new ByteArrayInputStream(new byte[]{1}), 0L));
        assertThrows(IllegalArgumentException.class, () -> storage.streaming(invalidId));
        assertThrows(IllegalArgumentException.class, () -> storage.remove(invalidId));
        assertThrows(IllegalArgumentException.class, () -> storage.remove(List.of(invalidId == null ? ".." : invalidId)));

        assertTrue(Files.exists(outsideSecret));
        assertEquals("do-not-touch", Files.readString(outsideSecret));
    }
}
