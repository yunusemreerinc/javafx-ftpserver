package com.ftpuploader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BinaryInspectorTest {

    @TempDir
    Path directory;

    private BinaryInfo inspect(byte[] content) throws IOException {
        return BinaryInspector.inspect(Files.write(directory.resolve("test.bin"), content));
    }

    private BinaryInfo inspectText(String content) throws IOException {
        return inspect(content.getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void computesKnownChecksums() throws IOException {
        BinaryInfo info = inspectText("123456789");
        assertEquals(9, info.getSize());
        assertEquals("CBF43926", info.getCrc32());
        assertEquals("25f9e794323b453885f5181f1b624d0b", info.getMd5());
        assertEquals("15e2b0d3c33891ebb0f1ef609ec419420c20e320ce94c65fbc8c3312448eb225", info.getSha256());
        assertEquals("Ham binary", info.getFormat());
        assertNull(info.getWarning());
    }

    @Test
    void readsArmElfHeader() throws IOException {
        ByteBuffer elf = ByteBuffer.allocate(52).order(ByteOrder.LITTLE_ENDIAN);
        elf.put(new byte[]{0x7F, 'E', 'L', 'F', 1, 1, 1});
        elf.putShort(16, (short) 2).putShort(18, (short) 40).putInt(24, 0x08000101);
        BinaryInfo info = inspect(elf.array());
        assertEquals("ELF", info.getFormat());
        assertEquals("32 bit", info.getFormatDetails().get("Sınıf"));
        assertEquals("Little endian", info.getFormatDetails().get("Bayt sırası"));
        assertEquals("ARM", info.getFormatDetails().get("Mimari"));
        assertEquals("0x08000101", info.getFormatDetails().get("Giriş adresi"));
    }

    @Test
    void readsBigEndian64BitElfHeader() throws IOException {
        ByteBuffer elf = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN);
        elf.put(new byte[]{0x7F, 'E', 'L', 'F', 2, 2, 1});
        elf.putShort(16, (short) 2).putShort(18, (short) 21).putLong(24, 0x1_0000_0000L);
        BinaryInfo info = inspect(elf.array());
        assertEquals("64 bit", info.getFormatDetails().get("Sınıf"));
        assertEquals("PowerPC 64", info.getFormatDetails().get("Mimari"));
        assertEquals("0x100000000", info.getFormatDetails().get("Giriş adresi"));
    }

    @Test
    void readsIntelHexAddressRange() throws IOException {
        BinaryInfo info = inspectText(":020000040800F2\r\n:0400100001020304E2\r\n:00000001FF\r\n");
        assertEquals("Intel HEX", info.getFormat());
        assertEquals("0x08000010 – 0x08000013", info.getFormatDetails().get("Adres aralığı"));
        assertEquals("4 bayt", info.getFormatDetails().get("Veri boyutu"));
        assertNull(info.getWarning());
    }

    @Test
    void warnsAboutDamagedIntelHex() throws IOException {
        assertTrue(inspectText(":0400100001020304E3\n:00000001FF\n").getWarning().contains("1 satır"));
        assertTrue(inspectText(":0400100001020304E2\n").getWarning().contains("eksik"));
    }

    @Test
    void readsUImageHeaderAndDetectsTruncation() throws IOException {
        ByteBuffer image = ByteBuffer.allocate(64 + 100);
        image.putInt(0, 0x27051956).putInt(12, 100).putInt(16, 0x80008000).putInt(20, 0x80008040);
        image.position(32);
        image.put("Linux".getBytes(StandardCharsets.US_ASCII));
        CRC32 crc = new CRC32();
        crc.update(image.array(), 0, 64);
        image.putInt(4, (int) crc.getValue());

        BinaryInfo info = inspect(image.array());
        assertEquals("U-Boot uImage", info.getFormat());
        assertEquals("Linux", info.getFormatDetails().get("İmaj adı"));
        assertEquals("0x80008000", info.getFormatDetails().get("Yükleme adresi"));
        assertNull(info.getWarning());

        BinaryInfo truncated = inspect(Arrays.copyOf(image.array(), 120));
        assertTrue(truncated.getWarning().contains("kısa"));
    }

    @Test
    void warnsAboutEmptyFile() throws IOException {
        BinaryInfo info = inspect(new byte[0]);
        assertEquals(0, info.getSize());
        assertNotNull(info.getWarning());
    }
}
