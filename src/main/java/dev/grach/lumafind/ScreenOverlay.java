package dev.grach.lumafind;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3x2f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Shader packs (Iris) redraw the world through their own pipeline and wipe vanilla gizmos.
 * When a pack is active the highlights are projected to the screen and drawn as part of the HUD instead.
 */
final class ScreenOverlay {
    record Segment(Vec3 a, Vec3 b, int color, double width) {}
    record Label(Vec3 at, String text, int color) {}
    record Frame(List<Segment> segments, List<Vec3> tracers, int tracerColor, List<Label> labels, float weight) {}

    static volatile Frame frame;
    private static Method irisInUse;
    private static Object iris;
    private static boolean irisChecked;
    private ScreenOverlay() {}

    static boolean shaders() {
        if (!irisChecked) {
            irisChecked = true;
            try {
                Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                iris = api.getMethod("getInstance").invoke(null);
                irisInUse = api.getMethod("isShaderPackInUse");
            } catch (Throwable ignored) {
                irisInUse = null;
            }
        }
        if (irisInUse == null) return false;
        try {
            return (boolean) irisInUse.invoke(iris);
        } catch (Throwable e) {
            return false;
        }
    }

    static void render(GuiGraphicsExtractor g, DeltaTracker delta) {
        Frame f = frame;
        var mc = Minecraft.getInstance();
        if (f == null || mc.level == null || !shaders()) return;
        var camera = mc.gameRenderer.mainCamera();
        if (!camera.isInitialized()) return;
        Vec3 eye = camera.position();
        Matrix4f view = camera.getViewRotationMatrix(new Matrix4f());
        Matrix4f projection = new Matrix4f(((WorldProjection) mc.gameRenderer).lumafind$projection());
        int w = g.guiWidth(), h = g.guiHeight();
        var p = new Projector(view, projection, eye, w, h);
        // Same shaded 3D beams as the in-world outline (Create style), far ones painted first.
        var beams = new ArrayList<>(f.segments());
        beams.sort(Comparator.comparingDouble((Segment s) -> -s.a().add(s.b()).scale(.5).distanceToSqr(eye)));
        for (var s : beams) p.beam(g, s);
        float cx = w / 2f, cy = h / 2f;
        for (var t : f.tracers()) {
            float[] end = p.point(t);
            if (end == null) {
                // Behind the camera: point the line toward the screen edge on that side.
                var v = p.toView(t);
                double len = Math.hypot(v.x, v.y);
                if (len < 1e-6) continue;
                float k = Math.max(w, h);
                end = new float[]{cx + (float) (v.x / len) * k, cy - (float) (v.y / len) * k};
            }
            line(g, cx, cy, end[0], end[1], f.tracerColor(), 1);
        }
        var font = mc.font;
        for (var l : f.labels()) {
            float[] at = p.point(l.at());
            if (at == null) continue;
            int tw = font.width(l.text());
            int x = Math.round(at[0] - tw / 2f), y = Math.round(at[1] - 9);
            g.fill(x - 2, y - 2, x + tw + 2, y + 9, 0x60000000);
            g.text(font, l.text(), x, y, l.color(), false);
        }
    }

    private static final class Projector {
        final Matrix4f view, projection;
        final Vec3 eye;
        final int w, h;
        static final float NEAR = .05f;

        Projector(Matrix4f view, Matrix4f projection, Vec3 eye, int w, int h) {
            this.view = view;
            this.projection = projection;
            this.eye = eye;
            this.w = w;
            this.h = h;
        }

        Vector3f toView(Vec3 p) {
            return view.transformPosition(new Vector3f((float) (p.x - eye.x), (float) (p.y - eye.y), (float) (p.z - eye.z)));
        }

        float[] screen(Vector3f v) {
            var c = projection.transform(new Vector4f(v, 1));
            if (c.w <= 1e-6f) return null;
            return new float[]{(c.x / c.w + 1) * .5f * w, (1 - c.y / c.w) * .5f * h};
        }

        float[] point(Vec3 p) {
            var v = toView(p);
            return v.z > -NEAR ? null : screen(v);
        }

        void beam(GuiGraphicsExtractor g, Segment s) {
            new OutlineGeometry.Edge(s.a(), s.b()).beam(s.width(), face -> {
                if (face.faces(eye)) quad(g, face.a(), face.b(), face.c(), face.d(), OutlineGeometry.beamColor(s.color(), face.side()));
            });
        }

        /** A projected beam face is close to a parallelogram: draw it as a unit square stretched by an affine pose. */
        void quad(GuiGraphicsExtractor g, Vec3 a, Vec3 b, Vec3 c, Vec3 d, int color) {
            float[] pa = point(a), pb = point(b), pc = point(c), pd = point(d);
            if (pa == null || pb == null || pc == null || pd == null) return;
            float ux = (pb[0] - pa[0] + pc[0] - pd[0]) * .5f, uy = (pb[1] - pa[1] + pc[1] - pd[1]) * .5f;
            float vx = (pd[0] - pa[0] + pc[0] - pb[0]) * .5f, vy = (pd[1] - pa[1] + pc[1] - pb[1]) * .5f;
            if (Math.abs(ux) + Math.abs(uy) + Math.abs(vx) + Math.abs(vy) > 40000) return;
            if (ux * vy - uy * vx < 0) { float t = ux; ux = vx; vx = t; t = uy; uy = vy; vy = t; }
            g.pose().pushMatrix();
            g.pose().mul(new Matrix3x2f(ux, uy, vx, vy, pa[0], pa[1]));
            g.fill(0, 0, 1, 1, color);
            g.pose().popMatrix();
        }

        void line(GuiGraphicsExtractor g, Vec3 a, Vec3 b, int color, float thick) {
            var va = toView(a);
            var vb = toView(b);
            boolean ina = va.z <= -NEAR, inb = vb.z <= -NEAR;
            if (!ina && !inb) return;
            if (!ina || !inb) {
                float t = (-NEAR - va.z) / (vb.z - va.z);
                var cut = new Vector3f(va).lerp(vb, t);
                if (!ina) va = cut; else vb = cut;
            }
            float[] sa = screen(va), sb = screen(vb);
            if (sa == null || sb == null) return;
            ScreenOverlay.line(g, sa[0], sa[1], sb[0], sb[1], color, thick);
        }
    }

    static void line(GuiGraphicsExtractor g, float x0, float y0, float x1, float y1, int color, float thick) {
        float dx = x1 - x0, dy = y1 - y0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < .5f || len > 20000) return;
        int t = Math.max(1, Math.round(thick));
        g.pose().pushMatrix();
        g.pose().translate(x0, y0);
        g.pose().rotate((float) Math.atan2(dy, dx));
        g.fill(0, -t / 2, Math.round(len), -t / 2 + t, color);
        g.pose().popMatrix();
    }
}
