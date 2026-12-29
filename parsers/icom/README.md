# Icom ID-52 RxHist*.dat Binary Format Specification

Received D-STAR pictures on the Icom ID-52 are stored on the microSD card as fixed-size (1,075,712-byte / 2,101-sector) container files using little-endian integers and tagged chunks (HEAD, THUM, LINR).

1. File Header (0x0000 – 0x004B, 76 bytes)


| Offset | Size | Type | Description / Example |
| --- | --- | --- | --- |
| 0x0000 | 16 B | ASCII (null-padded) | Radio model identifier ("ID-52") |
| 0x0010 | 36 B | ASCII (null-padded) | Container type ("RX Picture History") |
| 0x0034 | 8 B | ASCII | Firmware / format version (e.g., "1.25-000") |
| 0x003C | 4 B | uint32 (LE) | Active record count / slot flag (0x00000001) |
| 0x0040 | 12 B | Reserved | Zero-padded (0x00) |

2. Record Metadata Chunk: HEAD (0x004C – 0x011B, 208 bytes)


| Relative Offset | Absolute Offset | Size | Type | Description |
| --- | --- | --- | --- | --- |
| +0x00 | 0x004C | 4 B | ASCII | Chunk magic tag ("HEAD" / 48 45 41 44) |
| +0x04 | 0x0050 | 4 B | uint32 (LE) | Chunk length including header (208 / 0x000000D0) |
| +0x08 | 0x0054 | 16 B | ASCII (space-padded) | Sender callsign (MY, e.g., "DF3RP           ") |
| +0x18 | 0x0068 | 2 B | Bitfield / Flags | Reception status flags (e.g., 0x02 0x20) |
| +0x1A | 0x006A | 6 B | BCD (YY MM DD HH MM SS) | RX timestamp (e.g., 23 12 28 15 43 50 → 2023-12-28 15:43:50) |
| +0x20 | 0x0070 | 40 B | Binary / Bitmap | 1-bit monochrome status/badge graphic (0x01 0x00 + 38 B data) |
| +0x48 | 0x0098 | 136 B | Reserved | Zero-padded (0x00) |

3. Preview Image Chunk: THUM (0x011C – 0x025923, 153,608 bytes)


| Relative Offset | Absolute Offset | Size | Type | Description |
| --- | --- | --- | --- | --- |
| +0x00 | 0x011C | 4 B | ASCII | Chunk magic tag ("THUM" / 54 48 55 4D) |
| +0x04 | 0x0120 | 4 B | uint32 (LE) | Chunk length including header (153,608 / 0x00025808) |
| +0x08 | 0x0124 | 153,600 B | uint16[] (LE) | 320 × 240 preview stored as 20 × 15 macroblocks (16 × 16 px, 512 B/tile) in RGB565 |

4. Main Image Chunk: LINR (0x025924 – 0x10692B, 921,608 bytes)


| Relative Offset | Absolute Offset | Size | Type | Description |
| --- | --- | --- | --- | --- |
| +0x00 | 0x025924 | 4 B | ASCII | Chunk magic tag ("LINR" / 4C 49 4E 52) |
| +0x04 | 0x025928 | 4 B | uint32 (LE) | Chunk length including header (921,608 / 0x000E1008) |
| +0x08 | 0x02592C | 921,600 B | uint8[] | Linear macroblock buffer sized for up to 640 × 480 (40 × 30 tiles of 16 × 16 px, 768 B/tile) in BGR888 |

5. Trailing Sector Padding (0x10692C – 0x1069FF, 212 bytes)


| Offset | Size | Type | Description |
| --- | --- | --- | --- |
| 0x10692C | 212 B | Padding | Zero-filled (0x00) to align the file to an exact multiple of 512-byte SD sectors (2,101 × 512 = 1,075,712 B) |


Implementation Notes

* Macroblock Tiling (16 × 16): Both THUM and LINR store pixels in raster-ordered 16 × 16 macroblocks rather than full-width scanlines. Missing D-STAR RF packets appear as zero-filled (0x00) 16 × 16 blocks.
* Resolution Detection in LINR: The LINR buffer is always allocated for 640 × 480 × 3 (1,200 macroblocks). When a 320 × 240 image is received, only the first 300 macroblocks (230,400 bytes, 20 × 15 grid) contain pixel data and the remaining 900 blocks are 0x00.

