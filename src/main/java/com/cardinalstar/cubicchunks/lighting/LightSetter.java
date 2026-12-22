package com.cardinalstar.cubicchunks.lighting;

@FunctionalInterface
public interface LightSetter {

    void setLight(int x, int y, int z, byte light);

}
