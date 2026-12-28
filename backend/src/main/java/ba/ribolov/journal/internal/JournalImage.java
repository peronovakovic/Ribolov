package ba.ribolov.journal.internal;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Only pixels are retained. Original filenames and camera metadata (including GPS) stay out of the journal. */
final class JournalImage {
    private static final int LIMIT = 1_048_576;

    static byte[] clean(String data) {
        if (data == null || data.isEmpty() || data.length() > 4 * ((LIMIT + 2) / 3)) throw invalid();
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(data); }
        catch (IllegalArgumentException ex) { throw invalid(); }
        if (bytes.length > LIMIT) throw invalid();
        var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(stream, true, true);
            if (reader.getWidth(0) > 1600 || reader.getHeight(0) > 1600) throw invalid();
            BufferedImage image = reader.read(0);
            var result = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "jpeg", result) || result.size() > LIMIT) throw invalid();
            return result.toByteArray();
        } catch (IOException | RuntimeException ex) {
            throw invalid();
        } finally { reader.dispose(); }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Fotografija nije ispravna. Odaberite JPEG do 1 MB i 1600 piksela po stranici.");
    }
}
