package com.cardinalstar.cubicchunks.util;

import lombok.Getter;

@Getter
public final class IntArray2D {

    private final int spanX;
    private final int spanY;
    private final int offsetX;
    private final int offsetY;
    private final int[] data;

    public IntArray2D(int spanX, int spanY, int offsetX, int offsetY, int[] data) {
        this.spanX = spanX;
        this.spanY = spanY;
        this.offsetX = offsetX;
        this.offsetY = offsetY;
        this.data = new int[spanX * spanY];
    }

    public IntArray2D(int spanX, int spanY, int offsetX, int offsetY) {
        this.spanX = spanX;
        this.spanY = spanY;
        this.offsetX = offsetX;
        this.offsetY = offsetY;
        this.data = new int[spanX * spanY];
    }

    public void set(final int x, final int y, final int value) {
        final int relx = x - offsetX;
        final int rely = y - offsetY;

        if (relx < 0 || relx >= spanX) return;
        if (rely < 0 || rely >= spanY) return;

        data[relx + (rely * spanX)] = value;
    }

    public int get(final int x, final int y) {
        final int relx = x - offsetX;
        final int rely = y - offsetY;

        if (relx < 0 || relx >= spanX) return 0;
        if (rely < 0 || rely >= spanY) return 0;

        return data[relx + (rely * spanX)];
    }
}
