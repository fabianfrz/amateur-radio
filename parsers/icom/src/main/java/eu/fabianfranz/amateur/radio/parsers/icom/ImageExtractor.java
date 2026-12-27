package eu.fabianfranz.amateur.radio.parsers.icom;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

import static java.nio.charset.StandardCharsets.US_ASCII;

/**
 * Parser and image extractor for Icom ID-52 D-STAR received picture history files
 * ({@code RxHist*.dat}).
 *
 * <h2>Container Layout (1,075,712 bytes / 2,101 SD sectors)</h2>
 * <ul>
 *   <li><b>File Header ({@code 0x0000..0x004B}, 76 B):</b> ASCII radio identifier ({@code "ID-52"}),
 *       container label ({@code "RX Picture History"}), firmware string (e.g., {@code "1.25-000"}),
 *       and little-endian {@code uint32} record flag at {@code 0x003C}.</li>
 *   <li><b>{@code HEAD} Chunk ({@code 0x004C..0x011B}, 208 B):</b> Record metadata containing the
 *       16-byte space-padded sender callsign ({@code +0x08}), 2-byte status flags ({@code +0x18}),
 *       6-byte BCD timestamp {@code YY MM DD HH MM SS} ({@code +0x1A}), and a 40-byte 1-bit monochrome
 *       status icon ({@code +0x20}).</li>
 *   <li><b>{@code THUM} Chunk ({@code 0x011C..0x025923}, 153,608 B):</b> {@code 320x240} preview image
 *       stored as {@code 20x15} raster-ordered {@code 16x16} macroblocks in little-endian RGB565
 *       (512 bytes per tile).</li>
 *   <li><b>{@code LINR} Chunk ({@code 0x025924..0x10692B}, 921,608 B):</b> Full-resolution pixel buffer
 *       sized for {@code 640x480} ({@code 40x30} macroblocks of {@code 16x16} pixels in BGR888,
 *       768 bytes per tile). When a {@code 320x240} image is received, only the first 300 macroblocks
 *       (230,400 bytes) are populated and the remaining 900 blocks are zero-filled.</li>
 *   <li><b>Sector Padding ({@code 0x10692C..0x1069FF}, 212 B):</b> Trailing {@code 0x00} bytes aligning
 *       the file to a 512-byte sector boundary.</li>
 * </ul>
 *
 * <p>All multi-byte integer fields use <b>little-endian</b> byte order. Unreceived D-STAR RF packets
 * appear as zero-filled ({@code 0x00}) {@code 16x16} macroblocks.</p>
 */
public class ImageExtractor {

    public static void main(String[] args) throws IOException {
        Path inputDir = args.length > 0 ? Paths.get(args[0]) : Paths.get(".");
        Path outputDir = args.length > 1 ? Paths.get(args[1]) : inputDir.resolve("extracted");
        Files.createDirectories(outputDir);

        int count = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(inputDir, "RxHist*.dat")) {
            for (Path datFile : stream) {
                if (extractFile(datFile, ((metadata, bufferedImage) -> {
                    try {
                        Path outPng = writeImageToFile(outputDir, metadata.baseName(), bufferedImage);

                        writeMetaDataFile(outputDir, metadata);

                        System.out.printf("Extracted %s (%s, %d/%d blocks)%n",
                                outPng.getFileName(), metadata.resolution(), metadata.totalBlocks() - metadata.missingBlocks(), metadata.totalBlocks());
                    } catch (IOException e) {
                        System.err.println("Failed to extract " + datFile.getFileName() + ": " + e.getMessage());
                    }
                }))) {
                    count++;
                }
            }
        }
        System.out.println("Done. Extracted " + count + " picture(s) into: " + outputDir.toAbsolutePath());
    }


    public static boolean extractFile(Path datFile, BiConsumer<Metadata, BufferedImage> consumer) throws IOException {
        byte[] data = Files.readAllBytes(datFile);
        return extractBuffer(data, datFile, consumer);
    }

    public static boolean extractBuffer(byte[] data, Path datFile, BiConsumer<Metadata, BufferedImage> consumer) throws IOException {
        if (data.length < 0x50) return false;

        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);

        String radioModel = new String(data, 0x00, 16, US_ASCII).trim();
        String fileType = new String(data, 0x10, 36, US_ASCII).trim();
        String fwVersion = new String(data, 0x34, 8, US_ASCII).trim();

        List<Integer> headOffsets = findAll(data, "HEAD".getBytes(US_ASCII));
        if (headOffsets.isEmpty()) {
            System.out.println("Skipping (no HEAD record): " + datFile.getFileName());
            return false;
        }

        boolean extractedAny = false;

        for (int headOffset : headOffsets) {
            int headLen = buf.getInt(headOffset + 4); // 0xD0 = 208 bytes

            // Parse D-STAR metadata from HEAD block
            String senderCallsign = new String(data, headOffset + 0x08, 16, US_ASCII).trim();
            int flag1 = data[headOffset + 0x18] & 0xFF;
            int flag2 = data[headOffset + 0x19] & 0xFF;

            // BCD Timestamp: YY MM DD HH MM SS
            String isoTimestamp = String.format("20%02X-%02X-%02X %02X:%02X:%02X",
                    data[headOffset + 0x1A], data[headOffset + 0x1B], data[headOffset + 0x1C],
                    data[headOffset + 0x1D], data[headOffset + 0x1E], data[headOffset + 0x1F]);
            String fileTimestamp = String.format("20%02X-%02X-%02X_%02X-%02X-%02X",
                    data[headOffset + 0x1A], data[headOffset + 0x1B], data[headOffset + 0x1C],
                    data[headOffset + 0x1D], data[headOffset + 0x1E], data[headOffset + 0x1F]);

            String baseName = getBaseName(datFile, senderCallsign, fileTimestamp);

            // Walk chunks after HEAD (THUM, LINR)
            int cursor = headOffset + headLen;
            BufferedImage image = null;
            String resolution = "unknown";
            int missingBlocks = 0;
            int totalBlocks = 0;

            while (cursor + 8 <= data.length) {
                String tag = new String(data, cursor, 4, US_ASCII);
                int chunkSize = buf.getInt(cursor + 4);
                if (chunkSize < 8 || cursor + chunkSize > data.length) {
                    break;
                }

                int payloadOffset = cursor + 8;
                int payloadSize = chunkSize - 8;

                if ("LINR".equals(tag) && payloadSize == 640 * 480 * 3) {
                    // Check whether image is 640x480 or 320x240 stored inside the 640x480 buffer
                    boolean hasUpperHalfData = !isAllZero(data, payloadOffset + (320 * 240 * 3), 320 * 240 * 3);
                    int width = hasUpperHalfData ? 640 : 320;
                    int height = hasUpperHalfData ? 480 : 240;

                    totalBlocks = (width / 16) * (height / 16);
                    missingBlocks = countEmptyBlocks(data, payloadOffset, totalBlocks, 768);
                    image = decodeTiledBgr888(data, payloadOffset, width, height, 16);
                    resolution = width + "x" + height;
                }

                cursor += chunkSize;
            }

            if (image != null) {

                var metaData = new Metadata(datFile, radioModel, fileType, fwVersion, senderCallsign, isoTimestamp, resolution, totalBlocks, missingBlocks, flag1, flag2, baseName);
                consumer.accept(metaData, image);
                extractedAny = true;
            }
        }
        return extractedAny;
    }

    private static String getBaseName(Path datFile, String senderCallsign, String fileTimestamp) {
        String safeCall = senderCallsign.isEmpty() ? "UNKNOWN" : senderCallsign.replaceAll("[^A-Za-z0-9_-]", "_");
        String sourceStem = datFile.getFileName().toString().replaceFirst("(?i)\\.dat$", "");
        return String.format("%s_%s_%s", sourceStem, safeCall, fileTimestamp);
    }

    private static Path writeImageToFile(Path outputDir, String baseName, BufferedImage image) throws IOException {
        Path outPng = outputDir.resolve(baseName + ".png");
        ImageIO.write(image, "PNG", outPng.toFile());
        return outPng;
    }

    public record Metadata(Path sourceFile, String radioModel, String fileType, String firmwareVersion,
                    String senderCallsign, String isoTimestamp, String resolution, int totalBlocks,
                    int missingBlocks, int flag1, int flag2, String baseName) {
        // nothing
    }

    private static void writeMetaDataFile(Path outputDir, Metadata metaData) throws IOException {
        String meta =
                "Source File     : " + metaData.sourceFile().getFileName() + System.lineSeparator() +
                "Radio / Format  : " + metaData.radioModel() + " / " + metaData.fileType() +
                " (FW " + metaData.firmwareVersion() + ")" + System.lineSeparator() +
                "Sender Callsign : " + metaData.senderCallsign() + System.lineSeparator() +
                "RX Timestamp    : " + metaData.isoTimestamp() + System.lineSeparator() +
                "Resolution      : " + metaData.resolution() + " (16x16 BGR888 macroblocks)" + System.lineSeparator() +
                String.format("RF Integrity    : %d / %d blocks received (%.1f%%)%n",
                        metaData.totalBlocks() - metaData.missingBlocks(), metaData.totalBlocks(),
                        100.0 * (metaData.totalBlocks() - metaData.missingBlocks()) / metaData.totalBlocks()) +
                String.format("Header Flags    : 0x%02X 0x%02X%n", metaData.flag1(), metaData.flag2());

        Path outMeta = outputDir.resolve(metaData.baseName() + ".txt");
        Files.writeString(outMeta, meta, StandardCharsets.UTF_8);
    }

    /**
     * Decodes raster-ordered {@code 16x16} BGR888 macroblocks from a {@code LINR} chunk payload into
     * a {@link BufferedImage}.
     *
     * @param data     raw {@code RxHist*.dat} file bytes
     * @param offset   byte offset immediately following the 8-byte {@code LINR} chunk header ({@code +0x08})
     * @param width    target image width in pixels (must be a multiple of {@code tileSize}, e.g., 320 or 640)
     * @param height   target image height in pixels (must be a multiple of {@code tileSize}, e.g., 240 or 480)
     * @param tileSize macroblock edge length in pixels ({@code 16} for Icom ID-52)
     * @return decoded RGB {@link BufferedImage}
     */
    private static BufferedImage decodeTiledBgr888(byte[] data, int offset, int width, int height, int tileSize) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int pos = offset;
        for (int ty = 0; ty < height; ty += tileSize) {
            for (int tx = 0; tx < width; tx += tileSize) {
                for (int y = 0; y < tileSize; y++) {
                    for (int x = 0; x < tileSize; x++) {
                        int b = data[pos] & 0xFF;
                        int g = data[pos + 1] & 0xFF;
                        int r = data[pos + 2] & 0xFF;
                        pos += 3;
                        img.setRGB(tx + x, ty + y, (r << 16) | (g << 8) | b);
                    }
                }
            }
        }
        return img;
    }

    private static boolean isAllZero(byte[] data, int offset, int length) {
        int end = Math.min(data.length, offset + length);
        for (int i = offset; i < end; i++) {
            if (data[i] != 0) return false;
        }
        return true;
    }

    private static int countEmptyBlocks(byte[] data, int offset, int blockCount, int blockBytes) {
        int empty = 0;
        for (int b = 0; b < blockCount; b++) {
            if (isAllZero(data, offset + b * blockBytes, blockBytes)) {
                empty++;
            }
        }
        return empty;
    }

    private static List<Integer> findAll(byte[] data, byte[] target) {
        List<Integer> offsets = new ArrayList<>();
        outer:
        for (int i = 0; i <= data.length - target.length; i++) {
            for (int j = 0; j < target.length; j++) {
                if (data[i + j] != target[j]) continue outer;
            }
            offsets.add(i);
        }
        return offsets;
    }
}