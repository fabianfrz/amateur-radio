package eu.fabianfranz.amateur.radio.parsers.icom;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ImageExtractorTest {
    final String TEST_DAT_FILE = "/RxHist017.dat";

    @TempDir
    private Path tempDir;

    private ImageExtractor.Metadata metadata;
    private BufferedImage image;

    @Test
    void testIt() throws IOException {

        var tempFile = tempDir.resolve("test.dat");

        byte[] blob;
        try (var blobIS = ImageExtractorTest.class.getResourceAsStream(TEST_DAT_FILE)) {
            blob = blobIS.readAllBytes();
        }

        var isExtracted = ImageExtractor.extractBuffer(blob, tempFile,
            (metadata1, bufferedImage) -> {
                metadata = metadata1;
                image = bufferedImage;
        });
        assertNotNull(image);
        assertTrue(isExtracted);
        assertEquals("ID-52", metadata.radioModel());
        assertEquals("OE9LTX", metadata.senderCallsign());
    }
}