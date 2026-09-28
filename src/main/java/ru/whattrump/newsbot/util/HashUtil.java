package ru.whattrump.newsbot.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** SHA-256 нормализованного текста — база точного дедупа */
public final class HashUtil {

    private HashUtil() {
    }

    public static String sha256(String raw) {
        String normalized = raw == null ? "" : raw.toLowerCase().replaceAll("\\s+", " ").strip();
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(normalized.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : h) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
