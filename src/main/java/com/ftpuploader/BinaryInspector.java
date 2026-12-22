package com.ftpuploader;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/** Dosyayı okuyup boyut, özet (hash) ve biçim bilgilerini çıkarır. */
public final class BinaryInspector {

    private static final int HEAD_SIZE = 512;
    private static final int UIMAGE_HEADER_SIZE = 64;
    private static final Pattern INTEL_HEX_LINE = Pattern.compile(":([0-9A-Fa-f]{2}){5,}");
    private static final Pattern SRECORD_LINE = Pattern.compile("S[0-9]([0-9A-Fa-f]{2}){4,}");

    private BinaryInspector() {
    }

    public static BinaryInfo inspect(Path file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
        if (!attributes.isRegularFile()) {
            throw new IOException("Normal bir dosya değil: " + file);
        }

        CRC32 crc = new CRC32();
        MessageDigest md5 = digest("MD5");
        MessageDigest sha256 = digest("SHA-256");
        byte[] head = new byte[HEAD_SIZE];
        int headLength = 0;
        long size = 0;

        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                crc.update(buffer, 0, read);
                md5.update(buffer, 0, read);
                sha256.update(buffer, 0, read);
                int toCopy = Math.min(read, HEAD_SIZE - headLength);
                System.arraycopy(buffer, 0, head, headLength, toCopy);
                headLength += toCopy;
                size += read;
            }
        }
        head = Arrays.copyOf(head, headLength);

        Format format = detect(file, head, size);
        return new BinaryInfo(file, size, attributes.lastModifiedTime(), format.name, format.details, format.warning,
                String.format(Locale.ROOT, "%08X", crc.getValue()), hex(md5.digest()), hex(sha256.digest()), head);
    }

    private static final class Format {
        final String name;
        final Map<String, String> details = new LinkedHashMap<>();
        String warning;

        Format(String name) {
            this.name = name;
        }
    }

    private static Format detect(Path file, byte[] head, long size) throws IOException {
        if (size == 0) {
            Format empty = new Format("Boş dosya");
            empty.warning = "Dosya boş, yüklenemez.";
            return empty;
        }
        if (startsWith(head, 0x7F, 'E', 'L', 'F') && head.length >= 52) {
            return elf(head);
        }
        if (startsWith(head, 0x27, 0x05, 0x19, 0x56) && head.length >= UIMAGE_HEADER_SIZE) {
            return uImage(head, size);
        }
        String firstLine = new String(head, StandardCharsets.ISO_8859_1).split("\r?\n", 2)[0].trim();
        if (INTEL_HEX_LINE.matcher(firstLine).matches()) {
            return intelHex(file);
        }
        if (SRECORD_LINE.matcher(firstLine).matches()) {
            return new Format("Motorola S-record");
        }
        if (startsWith(head, 0xD0, 0x0D, 0xFE, 0xED)) {
            return new Format("Device tree / FIT imajı");
        }
        if (startsWith(head, 'h', 's', 'q', 's')) {
            return new Format("SquashFS imajı");
        }
        if (startsWith(head, 'U', 'B', 'I', '#')) {
            return new Format("UBI imajı");
        }
        if (startsWith(head, 0x1F, 0x8B)) {
            return new Format("gzip arşivi");
        }
        if (startsWith(head, 0xFD, '7', 'z', 'X', 'Z', 0x00)) {
            return new Format("xz arşivi");
        }
        if (startsWith(head, 'P', 'K', 0x03, 0x04)) {
            return new Format("ZIP arşivi");
        }
        if (startsWith(head, 'M', 'Z')) {
            return new Format("Windows PE (EXE/DLL)");
        }
        return new Format("Ham binary");
    }

    private static Format elf(byte[] head) {
        Format format = new Format("ELF");
        boolean is64 = head[4] == 2;
        boolean littleEndian = head[5] != 2;
        ByteBuffer data = ByteBuffer.wrap(head).order(littleEndian ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        long entry = is64 ? data.getLong(24) : data.getInt(24) & 0xFFFFFFFFL;

        format.details.put("Sınıf", is64 ? "64 bit" : "32 bit");
        format.details.put("Bayt sırası", littleEndian ? "Little endian" : "Big endian");
        format.details.put("Mimari", elfMachine(data.getShort(18) & 0xFFFF));
        format.details.put("ELF türü", elfType(data.getShort(16) & 0xFFFF));
        format.details.put("Giriş adresi", address(entry));
        return format;
    }

    private static String elfMachine(int machine) {
        switch (machine) {
            case 3: return "x86";
            case 8: return "MIPS";
            case 20: return "PowerPC";
            case 21: return "PowerPC 64";
            case 40: return "ARM";
            case 42: return "SuperH";
            case 62: return "x86-64";
            case 83: return "AVR";
            case 94: return "Xtensa";
            case 105: return "MSP430";
            case 183: return "AArch64";
            case 189: return "MicroBlaze";
            case 243: return "RISC-V";
            default: return "Bilinmiyor (" + machine + ")";
        }
    }

    private static String elfType(int type) {
        switch (type) {
            case 1: return "Nesne dosyası (REL)";
            case 2: return "Çalıştırılabilir (EXEC)";
            case 3: return "Paylaşımlı / PIE (DYN)";
            case 4: return "Core dump";
            default: return "Bilinmiyor (" + type + ")";
        }
    }

    private static Format uImage(byte[] head, long size) {
        Format format = new Format("U-Boot uImage");
        ByteBuffer data = ByteBuffer.wrap(head).order(ByteOrder.BIG_ENDIAN);
        long payload = data.getInt(12) & 0xFFFFFFFFL;
        int nameEnd = 32;
        while (nameEnd < UIMAGE_HEADER_SIZE && head[nameEnd] != 0) {
            nameEnd++;
        }
        format.details.put("İmaj adı", new String(head, 32, nameEnd - 32, StandardCharsets.UTF_8));
        format.details.put("Veri boyutu", Formats.size(payload));
        format.details.put("Yükleme adresi", address(data.getInt(16) & 0xFFFFFFFFL));
        format.details.put("Giriş adresi", address(data.getInt(20) & 0xFFFFFFFFL));

        // Başlık CRC'si, CRC alanının kendisi sıfırlanarak hesaplanır.
        byte[] header = Arrays.copyOf(head, UIMAGE_HEADER_SIZE);
        Arrays.fill(header, 4, 8, (byte) 0);
        CRC32 crc = new CRC32();
        crc.update(header, 0, header.length);
        if (crc.getValue() != (data.getInt(4) & 0xFFFFFFFFL)) {
            format.warning = "uImage başlık CRC'si hatalı.";
        } else if (size < UIMAGE_HEADER_SIZE + payload) {
            format.warning = "Dosya, uImage başlığında yazan boyuttan kısa.";
        }
        return format;
    }

    private static Format intelHex(Path file) throws IOException {
        Format format = new Format("Intel HEX");
        long base = 0;
        long lowest = Long.MAX_VALUE;
        long highest = -1;
        long dataBytes = 0;
        long badLines = 0;
        boolean endRecord = false;

        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1)) {
            String line;
            while (!endRecord && (line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) {
                    continue;
                }
                byte[] record = parseIntelHexLine(line);
                if (record == null) {
                    badLines++;
                    continue;
                }
                int count = record[0] & 0xFF;
                int offset = word(record, 1);
                switch (record[3]) {
                    case 0:
                        if (count > 0) {
                            lowest = Math.min(lowest, base + offset);
                            highest = Math.max(highest, base + offset + count - 1);
                            dataBytes += count;
                        }
                        break;
                    case 1:
                        endRecord = true;
                        break;
                    case 2:
                        base = count == 2 ? (long) word(record, 4) << 4 : base;
                        break;
                    case 4:
                        base = count == 2 ? (long) word(record, 4) << 16 : base;
                        break;
                    default:
                        break;
                }
            }
        }

        format.details.put("Veri boyutu", Formats.size(dataBytes));
        if (highest >= 0) {
            format.details.put("Adres aralığı", address(lowest) + " – " + address(highest));
        }
        if (badLines > 0) {
            format.warning = "Sağlaması (checksum) hatalı veya bozuk " + badLines + " satır var.";
        } else if (!endRecord) {
            format.warning = "Dosya sonu kaydı yok, dosya eksik olabilir.";
        }
        return format;
    }

    /** Satırı bayt dizisine çevirir; satır bozuksa {@code null} döner. */
    private static byte[] parseIntelHexLine(String line) {
        if (!INTEL_HEX_LINE.matcher(line).matches()) {
            return null;
        }
        byte[] record = new byte[(line.length() - 1) / 2];
        int sum = 0;
        for (int i = 0; i < record.length; i++) {
            record[i] = (byte) Integer.parseInt(line.substring(1 + i * 2, 3 + i * 2), 16);
            sum += record[i];
        }
        boolean lengthMatches = record.length == (record[0] & 0xFF) + 5;
        return lengthMatches && (sum & 0xFF) == 0 ? record : null;
    }

    private static int word(byte[] data, int index) {
        return (data[index] & 0xFF) << 8 | data[index + 1] & 0xFF;
    }

    private static boolean startsWith(byte[] data, int... magic) {
        if (data.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if ((data[i] & 0xFF) != magic[i]) {
                return false;
            }
        }
        return true;
    }

    private static String address(long value) {
        return String.format(Locale.ROOT, "0x%08X", value);
    }

    private static String hex(byte[] data) {
        StringBuilder text = new StringBuilder(data.length * 2);
        for (byte b : data) {
            text.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        return text.toString();
    }

    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
