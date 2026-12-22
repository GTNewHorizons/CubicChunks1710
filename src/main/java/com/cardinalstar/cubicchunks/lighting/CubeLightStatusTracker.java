package com.cardinalstar.cubicchunks.lighting;

import com.cardinalstar.cubicchunks.util.Consumer3D;
import com.cardinalstar.cubicchunks.util.HashMap3D;
import com.cardinalstar.cubicchunks.util.HashSet3D;

public class CubeLightStatusTracker {

    private final HashSet3D loadedCubes = new HashSet3D();
    private final HashSet3D litCubes = new HashSet3D();

    private final HashMap3D<PendingState> changedCubes = new HashMap3D<>();

    private enum PendingState {
        Add,
        Remove
    }

    public void onCubeLoaded(int cubeX, int cubeY, int cubeZ) {
        if (loadedCubes.add(cubeX, cubeY, cubeZ)) {
            onCubeChanged(cubeX, cubeY, cubeZ);
        }
    }

    public void onCubeUnloaded(int cubeX, int cubeY, int cubeZ) {
        if (loadedCubes.remove(cubeX, cubeY, cubeZ)) {
            onCubeChanged(cubeX, cubeY, cubeZ);
        }
    }

    private void onCubeChanged(int cubeX, int cubeY, int cubeZ) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    pollCube(cubeX + dx, cubeY + dy, cubeZ + dz);
                }
            }
        }
    }

    private void pollCube(int cubeX, int cubeY, int cubeZ) {
        boolean lightable = canFullyLight(cubeX, cubeY, cubeZ);
        boolean isFullyLit = litCubes.contains(cubeX, cubeY, cubeZ);

        if (lightable != isFullyLit) {
            changedCubes.put(cubeX, cubeY, cubeZ, lightable ? PendingState.Add : PendingState.Remove);
        } else {
            changedCubes.remove(cubeX, cubeY, cubeZ);
        }
    }

    public boolean canFullyLight(int cubeX, int cubeY, int cubeZ) {
        if (!loadedCubes.contains(cubeX, cubeY, cubeZ)) return false;

        for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;

                    if (!loadedCubes.contains(cubeX + dx, cubeY + dy, cubeZ + dz)) return false;
                }
            }
        }

        return true;
    }

    public void forEachEvent(Consumer3D fullyLightCubes) {
        changedCubes.forEach((x, y, z, state) -> {
            boolean ready = state == PendingState.Add;

            if (ready) {
                litCubes.add(x, y, z);
                fullyLightCubes.accept(x, y, z);
            } else {
                litCubes.remove(x, y, z);
            }
        });

        changedCubes.clear();
    }
}
