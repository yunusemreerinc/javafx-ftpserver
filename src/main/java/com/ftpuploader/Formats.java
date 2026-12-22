package com.ftpuploader;

import java.util.Locale;

/** Ekranda gösterilen metin biçimleri. */
final class Formats {

    private static final Locale TURKISH = new Locale("tr", "TR");

    private Formats() {
    }

    static String size(long bytes) {
        String exact = String.format(TURKISH, "%,d bayt", bytes);
        if (bytes < 1024) {
            return exact;
        }
        if (bytes < 1024 * 1024) {
            return String.format(TURKISH, "%.1f KB (%s)", bytes / 1024.0, exact);
        }
        return String.format(TURKISH, "%.1f MB (%s)", bytes / (1024.0 * 1024.0), exact);
    }

    /** Klasik "adres  hex  ASCII" dökümü. */
    static String hexDump(byte[] data) {
        StringBuilder text = new StringBuilder();
        for (int row = 0; row < data.length; row += 16) {
            text.append(String.format(Locale.ROOT, "%08X  ", row));
            StringBuilder ascii = new StringBuilder();
            for (int i = row; i < row + 16; i++) {
                if (i < data.length) {
                    int value = data[i] & 0xFF;
                    text.append(String.format(Locale.ROOT, "%02X ", value));
                    ascii.append(value >= 0x20 && value < 0x7F ? (char) value : '.');
                } else {
                    text.append("   ");
                }
                if (i == row + 7) {
                    text.append(' ');
                }
            }
            text.append(' ').append(ascii).append('\n');
        }
        return text.toString();
    }
}
