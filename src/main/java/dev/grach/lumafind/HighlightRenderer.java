package dev.grach.lumafind;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.rendering.v1.FabricRenderState;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.Gizmo;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.LineGizmo;
import net.minecraft.gizmos.SimpleGizmoCollector;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Draws every known storage holding the searched item, through blocks and at any distance. */
final class HighlightRenderer {
    private static final int MAX_DRAW = 256, MAX_TRACERS = 24, MAX_LABELS = 12;
    /** Beyond this distance boxes are drawn as a scaled proxy closer to the camera, so the far plane never clips them. */
    private static final double PROXY = 96;

    private record Mark(AABB box, VoxelShape shape, Object id, double distance, int count, boolean trader) {}
    private record Tracer(Vec3 target, int color) {}
    private record Overlay(List<SimpleGizmoCollector.GizmoInstance> outlines, List<Tracer> tracers) {}

    private static final RenderStateDataKey<Overlay> OVERLAY = RenderStateDataKey.create(() -> "LumaFind highlights");
    private static final Map<Object, Long> entered = new HashMap<>();
    /** What each visible mark looked like last frame, so it can shrink away smoothly once it is gone. */
    private record Drawn(OutlineGeometry geometry, double size) {}
    private record Leaving(Drawn drawn, long start) {}
    private static final Map<Object, Drawn> drawn = new HashMap<>();
    private static final Map<Object, Leaving> leaving = new HashMap<>();

    static int lastFound, lastInView;
    private HighlightRenderer() {}

    static void extract(LevelExtractionContext context) {
        var mc = Minecraft.getInstance();
        var settings = LumaFind.SETTINGS;
        FabricRenderState state = (FabricRenderState) context.levelState();
        state.setData(OVERLAY, null);
        ScreenOverlay.frame = null;
        String target = settings.target;
        if (mc.level == null || mc.player == null) {
            entered.clear();
            drawn.clear();
            leaving.clear();
            return;
        }
        if (target == null) {
            fadeOnly(state, context, settings);
            return;
        }
        var camera = context.camera();
        Vec3 eye = camera.position();
        Vec3 lens = new Vec3(camera.forwardVector());
        double limit = settings.maxDistance == FinderSettings.UNLIMITED ? Double.MAX_VALUE : (double) settings.maxDistance * settings.maxDistance;
        String dim = InventoryIndex.dimension(mc);

        var found = new ArrayList<Mark>();
        for (var chest : LumaFind.STORAGE.holding(dim, target)) {
            if (chest.position() == null) continue;
            BlockPos p = BlockPos.of(chest.position());
            double d = p.distToCenterSqr(eye.x, eye.y, eye.z);
            if (d > limit) continue;
            if (InventoryIndex.trader(chest)) {
                // A loaded villager is drawn from the live entity below; otherwise at its last known spot.
                if (mc.level.hasChunkAt(p)) continue;
                found.add(new Mark(new AABB(p.getX() + .2, p.getY(), p.getZ() + .2, p.getX() + .8, p.getY() + 1.95, p.getZ() + .8),
                        null, chest.entity(), d, InventoryIndex.amount(chest, target), true));
                continue;
            }
            VoxelShape shape = null;
            if (mc.level.hasChunkAt(p)) {
                if (!InventoryIndex.sameBlock(mc, chest, p)) continue; // broken or replaced, the index will catch up
                shape = blockShape(mc, p);
                var bs = mc.level.getBlockState(p);
                if (bs.getBlock() instanceof ChestBlock && bs.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
                    BlockPos other = p.relative(ChestBlock.getConnectedDirection(bs));
                    if (mc.level.getBlockState(other).is(bs.getBlock())) shape = Shapes.or(shape, blockShape(mc, other));
                }
            }
            AABB box = shape == null ? new AABB(p) : shape.bounds();
            found.add(new Mark(box, shape, p, d, InventoryIndex.amount(chest, target), false));
        }
        for (Entity entity : mc.level.entitiesForRendering()) {
            var chest = LumaFind.STORAGE.moving(dim, entity);
            if (chest == null || !InventoryIndex.has(chest, target)) continue;
            double d = entity.distanceToSqr(eye);
            if (d > limit) continue;
            float partial = context.deltaTracker().getGameTimeDeltaPartialTick(true);
            found.add(new Mark(entity.getInterpolatedBoundingBox(partial), null, entity.getStringUUID(), d, InventoryIndex.amount(chest, target),
                    InventoryIndex.trader(chest)));
        }
        if (found.isEmpty()) {
            fadeOnly(state, context, settings);
            return;
        }
        found.sort(Comparator.comparingDouble(Mark::distance));
        lastFound = found.size();
        lastInView = 0;
        if (found.size() > MAX_DRAW) found.subList(MAX_DRAW, found.size()).clear();

        var frustum = camera.getCullFrustum();
        long now = System.nanoTime();
        var rendered = new HashSet<>();
        var overlay = new SimpleGizmoCollector();
        var brush = brush(settings);
        String name = Names.of(target);
        List<Tracer> tracers = new ArrayList<>();
        var hudSegments = new ArrayList<ScreenOverlay.Segment>();
        var hudTracers = new ArrayList<Vec3>();
        var hudLabels = new ArrayList<ScreenOverlay.Label>();
        int labels = 0;
        for (var mark : found) {
            double distance = Math.sqrt(mark.distance);
            AABB box = mark.box;
            // Far storages grow a little so they stay easy to spot.
            double grow = Math.max(0, (distance - 32) * .006);
            if (grow > 0) box = box.inflate(Math.min(grow, 2));
            double scale = 1;
            if (distance > PROXY) {
                scale = PROXY / distance;
                box = new AABB(eye.add(new Vec3(box.minX, box.minY, box.minZ).subtract(eye).scale(scale)),
                        eye.add(new Vec3(box.maxX, box.maxY, box.maxZ).subtract(eye).scale(scale)));
            }
            boolean inView = frustum.isVisible(box.inflate(.5));
            if (inView) lastInView++;
            rendered.add(mark.id);
            leaving.remove(mark.id);
            float appearance = OutlineGeometry.appearance(entered.computeIfAbsent(mark.id, k -> now), now);
            // Keep the outline a readable on-screen thickness however far the storage is.
            double size = Math.max(1, distance / 14) * scale;
            // Never let the beams get thicker than a small part of the box, or far boxes turn into a blob of lines.
            double sx = box.getXsize(), sy = box.getYsize(), sz = box.getZsize();
            double side = Math.max(Math.min(sx, sy), Math.min(Math.max(sx, sy), sz)); // middle side, flat shapes stay visible
            size = Math.min(size, side * .14 / (.018 + .019 * settings.weight));
            if (inView) {
                var geometry = mark.shape != null && scale == 1 && grow == 0 ? OutlineGeometry.of(mark.shape)
                        : OutlineGeometry.of(OutlineGeometry.box(box));
                add(overlay, geometry.gizmo(brush, lens.scale(-.004), 0, eye, size, appearance));
                drawn.put(mark.id, new Drawn(geometry, size));
                int hudColor = 0xff000000 | settings.color;
                for (var edge : geometry.edges()) hudSegments.add(new ScreenOverlay.Segment(edge.start(), edge.end(), hudColor,
                        OutlineGeometry.beamWidth(settings.weight, size, appearance)));
            }
            Vec3 center = box.getCenter();
            if (settings.tracers && tracers.size() < MAX_TRACERS) {
                int alpha = Math.round(settings.opacity * 2.55f * appearance);
                tracers.add(new Tracer(center, alpha << 24 | settings.color));
                hudTracers.add(center);
            }
            if (inView && settings.labels && labels < MAX_LABELS) {
                labels++;
                String text = mark.trader ? name + " · " + LumaFind.text("житель", "villager") + " · " + Math.round(distance) + "m"
                        : name + " ×" + mark.count + " · " + Math.round(distance) + "m";
                float textScale = (float) Math.max(.4, Math.min(distance, PROXY) * .045);
                hudLabels.add(new ScreenOverlay.Label(new Vec3(center.x, box.maxY + .3 * Math.max(scale, .3), center.z), text,
                        settings.color | Math.round(255 * appearance) << 24));
                add(overlay, new TextGizmo(new Vec3(center.x, box.maxY + .3 * Math.max(scale, .3), center.z), text,
                        TextGizmo.Style.forColorAndCentered(settings.color | Math.round(255 * appearance) << 24).withScale(textScale)));
            }
        }
        retire(rendered, now);
        drawLeaving(overlay, hudSegments, brush, lens, eye, settings, now);
        state.setData(OVERLAY, new Overlay(overlay.getGizmos(), tracers));
        ScreenOverlay.frame = new ScreenOverlay.Frame(hudSegments, hudTracers,
                Math.round(settings.opacity * 2.55f) << 24 | settings.color, hudLabels, settings.weight);
    }

    private static void retire(java.util.Set<?> keep, long now) {
        for (var id : entered.keySet()) {
            if (keep.contains(id)) continue;
            var last = drawn.get(id);
            if (last != null) leaving.put(id, new Leaving(last, now));
        }
        entered.keySet().retainAll(keep);
        drawn.keySet().retainAll(keep);
    }

    /** Marks that just disappeared play the appear animation backwards. */
    private static void drawLeaving(SimpleGizmoCollector overlay, List<ScreenOverlay.Segment> hud, GizmoStyle brush,
                                    Vec3 lens, Vec3 eye, FinderSettings settings, long now) {
        var it = leaving.values().iterator();
        int color = 0xff000000 | settings.color;
        while (it.hasNext()) {
            var l = it.next();
            float a = 1 - OutlineGeometry.appearance(l.start(), now);
            if (a <= .01f) {
                it.remove();
                continue;
            }
            add(overlay, l.drawn().geometry().gizmo(brush, lens.scale(-.004), 0, eye, l.drawn().size(), a));
            double width = OutlineGeometry.beamWidth(settings.weight, l.drawn().size(), a);
            for (var edge : l.drawn().geometry().edges()) hud.add(new ScreenOverlay.Segment(edge.start(), edge.end(), color, width));
        }
    }

    private static void fadeOnly(FabricRenderState state, LevelExtractionContext context, FinderSettings settings) {
        long now = System.nanoTime();
        retire(java.util.Set.of(), now);
        if (leaving.isEmpty()) return;
        var camera = context.camera();
        var overlay = new SimpleGizmoCollector();
        var hud = new ArrayList<ScreenOverlay.Segment>();
        drawLeaving(overlay, hud, brush(settings), new Vec3(camera.forwardVector()), camera.position(), settings, now);
        state.setData(OVERLAY, new Overlay(overlay.getGizmos(), List.of()));
        ScreenOverlay.frame = new ScreenOverlay.Frame(hud, List.of(), 0, List.of(), settings.weight);
    }

    private static void add(SimpleGizmoCollector collector, Gizmo gizmo) {
        collector.add(gizmo).setAlwaysOnTop();
    }

    static void submit(LevelRenderContext context) {
        var overlay = ((FabricRenderState) context.levelState()).getData(OVERLAY);
        if (overlay == null || ScreenOverlay.shaders()) return;
        var levelRenderer = context.levelRenderer();
        levelRenderer.addMainThreadGizmos(overlay.outlines());
        if (overlay.tracers().isEmpty()) return;
        var camera = context.levelState().cameraRenderState;
        var projection = ((WorldProjection) context.gameRenderer()).lumafind$projection();
        var view = RenderSystem.getModelViewMatrixCopy();
        Vec3 start = camera.pos.add(crosshairOffset(projection, view));
        var lines = new SimpleGizmoCollector();
        for (var tracer : overlay.tracers()) add(lines, new LineGizmo(start, tracer.target(), tracer.color(), 1.5f));
        levelRenderer.addMainThreadGizmos(lines.getGizmos());
    }

    static Vec3 crosshairOffset(Matrix4fc projection, Matrix4fc view) {
        float depth = projection.transformProject(new Vector3f(0, 0, -.65f)).z;
        var cameraRelative = new Matrix4f(projection).mul(view).invert().transformProject(new Vector3f(0, 0, depth));
        return new Vec3(cameraRelative);
    }

    static GizmoStyle brush(FinderSettings s) {
        int alpha = s.opacity * 255 / 100;
        int stroke = s.treatment == FinderSettings.Treatment.FILL ? 0 : 0xff000000 | s.color; // outline is always solid
        int fill = s.treatment == FinderSettings.Treatment.OUTLINE ? 0 : (alpha / 4) << 24 | s.color;
        return new GizmoStyle(stroke, s.weight, fill);
    }

    private static VoxelShape blockShape(Minecraft mc, BlockPos pos) {
        return OutlineGeometry.block(mc.level.getBlockState(pos), mc.level, pos).move(pos);
    }
}
