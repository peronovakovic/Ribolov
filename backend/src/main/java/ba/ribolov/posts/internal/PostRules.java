package ba.ribolov.posts.internal;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/** What a post may hold: its description and its files, whose type comes from their own signature. */
final class PostRules {
    static final int MAX_FILES = 10;
    static final long MAX_IMAGE = 5L * 1024 * 1024;
    static final long MAX_VIDEO = 50L * 1024 * 1024;
    static final long MAX_TOTAL = 100L * 1024 * 1024;

    record Media(PostMedia.Kind kind, String contentType, long size) {}

    private PostRules() {}

    static String description(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Napišite opis posta.");
        var text = value.strip();
        if (text.length() > Post.MAX_DESCRIPTION) throw new IllegalArgumentException("Opis može imati najviše 2000 znakova.");
        return text;
    }

    /** The type and size of one file, checked against the limits of its kind. */
    static Media media(InputStream content, long size) throws IOException {
        if (size <= 0) throw new IllegalArgumentException("Fajl je prazan.");
        byte[] head = content.readNBytes(16);
        String type = type(head);
        if (type == null) throw new IllegalArgumentException("Post prima slike PNG, JPEG ili WebP i video MP4, WebM ili MOV.");
        var kind = type.startsWith("image/") ? PostMedia.Kind.IMAGE : PostMedia.Kind.VIDEO;
        if (kind == PostMedia.Kind.IMAGE && size > MAX_IMAGE) throw new IllegalArgumentException("Slika može imati najviše 5 MB.");
        if (kind == PostMedia.Kind.VIDEO && size > MAX_VIDEO) throw new IllegalArgumentException("Video može imati najviše 50 MB.");
        return new Media(kind, type, size);
    }

    private static String type(byte[] head) {
        if (starts(head, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) return "image/png";
        if (starts(head, 0, 0xFF, 0xD8, 0xFF)) return "image/jpeg";
        if (starts(head, 0, 'R', 'I', 'F', 'F') && starts(head, 8, 'W', 'E', 'B', 'P')) return "image/webp";
        if (starts(head, 0, 0x1A, 0x45, 0xDF, 0xA3)) return "video/webm";
        if (starts(head, 4, 'f', 't', 'y', 'p')) {
            var brand = new String(Arrays.copyOfRange(head, 8, 12), java.nio.charset.StandardCharsets.US_ASCII);
            return brand.equals("qt  ") ? "video/quicktime" : "video/mp4";
        }
        return null;
    }
    private static boolean starts(byte[] data, int offset, int... signature) {
        if (data.length < offset + signature.length) return false;
        for (int i = 0; i < signature.length; i++) if ((data[offset + i] & 0xFF) != signature[i]) return false;
        return true;
    }
}
