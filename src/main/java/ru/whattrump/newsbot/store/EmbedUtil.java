package ru.whattrump.newsbot.store;

import java.nio.ByteBuffer;

/** Векторы эмбеддингов: float[] ↔ BLOB и косинусная близость */
public final class EmbedUtil {

    private EmbedUtil() {
    }

    public static byte[] toBytes(float[] v) {
        ByteBuffer b = ByteBuffer.allocate(v.length * 4);
        for (float f : v) {
            b.putFloat(f);
        }
        return b.array();
    }

    public static float[] toFloats(byte[] a) {
        if (a == null) {
            return null;
        }
        ByteBuffer b = ByteBuffer.wrap(a);
        float[] v = new float[a.length / 4];
        for (int i = 0; i < v.length; i++) {
            v[i] = b.getFloat();
        }
        return v;
    }

    /** 1.0 — одинаковы, 0.0 — не связаны */
    public static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) {
            return 0;
        }
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
