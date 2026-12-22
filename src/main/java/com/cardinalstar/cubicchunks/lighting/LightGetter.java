package com.cardinalstar.cubicchunks.lighting;

@FunctionalInterface
public interface LightGetter {

    byte getLight(int x, int y, int z);

}
