package ru.whattrump.newsbot.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** A captured payload. Callers receive copies, never the stored array. */
public final class MediaSnapshot {
    private static final int LIMIT = 45 * 1024 * 1024;
    private final byte[] bytes;
    private final String kind;

    public MediaSnapshot(String kind, byte[] bytes) {
        if (!"video".equals(kind) && !"photo".equals(kind)) throw new IllegalArgumentException("Тип медиа");
        if (bytes.length == 0 || bytes.length > LIMIT) throw new IllegalArgumentException("Размер медиа");
        this.kind = kind;
        this.bytes = bytes.clone();
    }

    public static MediaSnapshot captureVideo(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Ожидается файл");
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            return new MediaSnapshot("video", stream.readNBytes(LIMIT + 1));
        }
    }

    public String kind() { return kind; }

    public byte[] payload() { return bytes.clone(); }

    public String sha256() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
