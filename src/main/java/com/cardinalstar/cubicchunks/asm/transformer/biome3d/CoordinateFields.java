package com.cardinalstar.cubicchunks.asm.transformer.biome3d;

import org.jetbrains.annotations.Nullable;

/// Vanilla fields that hold an object's block coordinates. Each name is listed as its MCP name (dev) and its SRG name
/// (production, after FML's deobfuscation transformer).
enum CoordinateFields {

    TILE_ENTITY("I", "xCoord", "field_145851_c", "yCoord", "field_145848_d", "zCoord", "field_145849_e"),
    ENTITY("D", "posX", "field_70165_t", "posY", "field_70163_u", "posZ", "field_70161_v");

    enum Axis {
        X,
        Z
    }

    /// The fields' descriptor. Double fields must be converted to an int before they can be passed as a coordinate.
    final String desc;

    private final String xMcp, xSrg, yMcp, ySrg, zMcp, zSrg;

    CoordinateFields(String desc, String xMcp, String xSrg, String yMcp, String ySrg, String zMcp, String zSrg) {
        this.desc = desc;
        this.xMcp = xMcp;
        this.xSrg = xSrg;
        this.yMcp = yMcp;
        this.ySrg = ySrg;
        this.zMcp = zMcp;
        this.zSrg = zSrg;
    }

    /// Finds the field set that a field belongs to, if it is the X or Z field of one.
    @Nullable
    static CoordinateFields of(String name, String desc, Axis axis) {
        for (CoordinateFields fields : values()) {
            if (fields.desc.equals(desc) && fields.isAxis(name, axis)) return fields;
        }

        return null;
    }

    boolean isDouble() {
        return "D".equals(desc);
    }

    /// Returns the name of the Y field, in the same naming scheme as `name`.
    String yNameFor(String name) {
        return name.equals(xSrg) || name.equals(zSrg) ? ySrg : yMcp;
    }

    private boolean isAxis(String name, Axis axis) {
        return switch (axis) {
            case X -> name.equals(xMcp) || name.equals(xSrg);
            case Z -> name.equals(zMcp) || name.equals(zSrg);
        };
    }
}
