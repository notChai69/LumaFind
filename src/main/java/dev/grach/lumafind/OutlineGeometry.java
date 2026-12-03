package dev.grach.lumafind;

import dev.grach.lumafind.mixin.VoxelShapeAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.function.Consumer;

record OutlineGeometry(Edge[] edges, Face[] faces) {
    record Edge(Vec3 start, Vec3 end) {
        void beam(double width, Consumer<Face> emit) {
            double r = width * .5;
            boxFaces(Math.min(start.x, end.x) - r, Math.min(start.y, end.y) - r, Math.min(start.z, end.z) - r,
                    Math.max(start.x, end.x) + r, Math.max(start.y, end.y) + r, Math.max(start.z, end.z) + r, emit);
        }
    }
    record Face(Direction side, Vec3 a, Vec3 b, Vec3 c, Vec3 d) {
        boolean faces(Vec3 viewer) {
            return (viewer.x - a.x) * side.getStepX() + (viewer.y - a.y) * side.getStepY()
                    + (viewer.z - a.z) * side.getStepZ() > 0;
        }

        boolean touches(Edge edge) {
            return overlaps(a.x, c.x, edge.start.x, edge.end.x)
                    && overlaps(a.y, c.y, edge.start.y, edge.end.y)
                    && overlaps(a.z, c.z, edge.start.z, edge.end.z);
        }

        private static boolean overlaps(double a, double b, double start, double end) {
            double first = Math.max(Math.min(a, b), Math.min(start, end));
            double last = Math.min(Math.max(a, b), Math.max(start, end));
            return start == end ? first <= last : first < last;
        }
    }

    static VoxelShape block(BlockState state, BlockGetter world, BlockPos position) {
        var shape = state.getShape(world, position);
        return shape.isEmpty() ? Shapes.block() : shape;
    }

    static VoxelShape box(AABB bounds) {
        return Shapes.create(bounds.inflate(
                bounds.getXsize() < .002 ? .002 : 0,
                bounds.getYsize() < .002 ? .002 : 0,
                bounds.getZsize() < .002 ? .002 : 0));
    }

    static OutlineGeometry of(VoxelShape shape) {
        var edges = new ArrayList<Edge>();
        shape.forAllEdges((x0, y0, z0, x1, y1, z1) ->
                edges.add(new Edge(new Vec3(x0, y0, z0), new Vec3(x1, y1, z1))));
        return new OutlineGeometry(edges.toArray(Edge[]::new), exteriorFaces(shape));
    }

    static Face[] exteriorFaces(VoxelShape shape) {
        var faces = new ArrayList<Face>();
        var x = shape.getCoords(Direction.Axis.X);
        var y = shape.getCoords(Direction.Axis.Y);
        var z = shape.getCoords(Direction.Axis.Z);
        ((VoxelShapeAccessor) shape).lumafind$voxels().forAllFaces((side, cx, cy, cz) -> {
            double x0 = x.getDouble(cx), x1 = x.getDouble(cx + 1);
            double y0 = y.getDouble(cy), y1 = y.getDouble(cy + 1);
            double z0 = z.getDouble(cz), z1 = z.getDouble(cz + 1);
            faces.add(boxFace(side, x0, y0, z0, x1, y1, z1));
        });
        return faces.toArray(Face[]::new);
    }

    static float appearance(long start, long now) {
        float time = Math.clamp((now - start) / 220_000_000f, 0, 1);
        float remaining = 1 - time;
        return 1 - remaining * remaining * remaining;
    }

    static double beamWidth(float weight, double modelSize, float appearance) {
        return (.018 + .019 * weight) * modelSize * (.24 + .76 * appearance);
    }

    static int beamColor(int argb, Direction face) {
        float shade = switch (face) {
            case UP -> 1;
            case DOWN -> .65f;
            case NORTH, SOUTH -> .91f;
            case EAST, WEST -> .79f;
        };
        int r = Math.round((argb >>> 16 & 255) * shade);
        int g = Math.round((argb >>> 8 & 255) * shade);
        int b = Math.round((argb & 255) * shade);
        return argb & 0xff000000 | r << 16 | g << 8 | b;
    }

    Gizmo gizmo(GizmoStyle brush, Vec3 translation, float yaw, Vec3 eye, double modelSize, float appearance) {
        Vec3 viewer = eye.subtract(translation).yRot(-yaw);
        return (output, alpha) -> {
            float opacity = alpha * appearance;
            if (brush.hasFill()) {
                int color = brush.multipliedFill(opacity);
                for (Face face : faces) {
                    if (face.faces(viewer)) output.addQuad(place(face.a, translation, yaw), place(face.b, translation, yaw),
                            place(face.c, translation, yaw), place(face.d, translation, yaw), color);
                }
            }
            if (brush.hasStroke()) {
                int color = brush.multipliedStroke(opacity);
                double width = beamWidth(brush.strokeWidth(), modelSize, appearance);
                for (Edge edge : edges) {
                    edge.beam(width, face -> {
                        if (!face.faces(viewer)) return;
                        output.addQuad(place(face.a, translation, yaw), place(face.b, translation, yaw),
                                place(face.c, translation, yaw), place(face.d, translation, yaw), beamColor(color, face.side));
                    });
                }
            }
        };
    }

    private static void boxFaces(double x0, double y0, double z0, double x1, double y1, double z1, Consumer<Face> emit) {
        for (var side : SIDES) emit.accept(boxFace(side, x0, y0, z0, x1, y1, z1));
    }

    private static final Direction[] SIDES = Direction.values();

    private static Face boxFace(Direction side, double x0, double y0, double z0, double x1, double y1, double z1) {
        return switch (side) {
            case WEST -> quad(side, x0,y0,z0, x0,y0,z1, x0,y1,z1, x0,y1,z0);
            case EAST -> quad(side, x1,y0,z1, x1,y0,z0, x1,y1,z0, x1,y1,z1);
            case DOWN -> quad(side, x0,y0,z1, x0,y0,z0, x1,y0,z0, x1,y0,z1);
            case UP -> quad(side, x0,y1,z0, x0,y1,z1, x1,y1,z1, x1,y1,z0);
            case NORTH -> quad(side, x1,y0,z0, x0,y0,z0, x0,y1,z0, x1,y1,z0);
            case SOUTH -> quad(side, x0,y0,z1, x1,y0,z1, x1,y1,z1, x0,y1,z1);
        };
    }

    private static Vec3 place(Vec3 point, Vec3 translation, float yaw) {
        return (yaw == 0 ? point : point.yRot(yaw)).add(translation);
    }

    private static Face quad(Direction direction, double ax, double ay, double az, double bx, double by, double bz,
                             double cx, double cy, double cz, double dx, double dy, double dz) {
        return new Face(direction, new Vec3(ax, ay, az), new Vec3(bx, by, bz),
                new Vec3(cx, cy, cz), new Vec3(dx, dy, dz));
    }
}
