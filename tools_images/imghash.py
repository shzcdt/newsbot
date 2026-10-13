"""Крошечный хелпер: aHash (64 бит) и расстояние Хэмминга. Чистый Pillow."""

import os

import numpy as np
from PIL import Image


def ahash_file(path):
    """64-битный perceptual hash картинки (hex-строка) или None."""
    try:
        with Image.open(path) as im:
            g = im.convert("L").resize((8, 8), Image.LANCZOS)
        px = np.asarray(g, dtype=float)
        bits = px > px.mean()
        v = 0
        for b in bits.flatten():
            v = (v << 1) | int(b)
        return f"{v:016x}"
    except Exception:
        return None


def hamming(a, b):
    return bin(int(a, 16) ^ int(b, 16)).count("1")
