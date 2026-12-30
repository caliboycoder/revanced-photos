package dev.revancedphotos.pixeltools;

import java.util.ArrayList;
import java.util.List;

/** Splits a list into consecutive parts of at most `size` items. No Android classes. */
final class Chunks {
    private Chunks() {}

    static <T> List<List<T>> split(List<T> items, int size) {
        if (size <= 0) throw new IllegalArgumentException("size must be positive");
        List<List<T>> parts = new ArrayList<List<T>>();
        for (int from = 0; from < items.size(); from += size) {
            parts.add(new ArrayList<T>(items.subList(from, Math.min(items.size(), from + size))));
        }
        return parts;
    }
}
