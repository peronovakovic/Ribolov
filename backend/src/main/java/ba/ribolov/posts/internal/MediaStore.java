package ba.ribolov.posts.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** The files of posts, in one directory, each under a random key; never under a name the user chose. */
@Component
class MediaStore {
    private final Path directory;
    MediaStore(@Value("${ribolov.media.directory:.cache/media}") String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    /** Writes the file completely before it gets its key, so a key always names a whole file. */
    String write(InputStream content) throws IOException {
        Files.createDirectories(directory);
        String key = UUID.randomUUID().toString();
        Path partial = directory.resolve(key + ".part");
        try {
            Files.copy(content, partial);
            Files.move(partial, path(key), StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(partial); }
        return key;
    }

    Path path(String key) {
        UUID.fromString(key);
        var path = directory.resolve(key).normalize();
        if (!path.getParent().equals(directory)) throw new IllegalArgumentException("Neispravan ključ fajla.");
        return path;
    }

    void delete(String key) {
        try { Files.deleteIfExists(path(key)); }
        catch (IOException error) { throw new UncheckedIOException(error); }
    }
}
