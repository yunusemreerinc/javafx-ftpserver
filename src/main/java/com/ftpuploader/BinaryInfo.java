package com.ftpuploader;

import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Seçilen bir dosyanın incelenmiş özellikleri. Değişmez (immutable). */
public final class BinaryInfo {

    private final Path path;
    private final long size;
    private final FileTime lastModified;
    private final String format;
    private final Map<String, String> formatDetails;
    private final String warning;
    private final String crc32;
    private final String md5;
    private final String sha256;
    private final byte[] head;

    BinaryInfo(Path path, long size, FileTime lastModified, String format, Map<String, String> formatDetails,
               String warning, String crc32, String md5, String sha256, byte[] head) {
        this.path = path;
        this.size = size;
        this.lastModified = lastModified;
        this.format = format;
        this.formatDetails = Collections.unmodifiableMap(new LinkedHashMap<>(formatDetails));
        this.warning = warning;
        this.crc32 = crc32;
        this.md5 = md5;
        this.sha256 = sha256;
        this.head = head.clone();
    }

    public Path getPath() {
        return path;
    }

    public String getName() {
        return path.getFileName().toString();
    }

    public long getSize() {
        return size;
    }

    public FileTime getLastModified() {
        return lastModified;
    }

    /** Algılanan biçim, örneğin "ELF" veya "Intel HEX". */
    public String getFormat() {
        return format;
    }

    /** Biçime özel alanlar (mimari, giriş adresi vb.), gösterim sırasıyla. */
    public Map<String, String> getFormatDetails() {
        return formatDetails;
    }

    /** Dosyada görülen bir sorun; sorun yoksa {@code null}. */
    public String getWarning() {
        return warning;
    }

    public String getCrc32() {
        return crc32;
    }

    public String getMd5() {
        return md5;
    }

    public String getSha256() {
        return sha256;
    }

    /** Hex önizleme için dosyanın ilk baytları. */
    public byte[] getHead() {
        return head.clone();
    }
}
