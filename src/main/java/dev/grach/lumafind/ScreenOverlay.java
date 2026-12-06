package dev.grach.lumafind;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.grach.lumafind.mixin.GameRendererBob;
import dev.grach.lumafind.mixin.GuiGraphicsState;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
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
 * When a pack is active the highlights are projected to the screen and drawn as part of the HUD instead:
 * the same shaded beams as in the world, as exact screen quads, far faces first.
 */
final class ScreenOverlay {
    record Segment(Vec3 a, Vec3 b, int color, double width) {}
    record Label(Vec3 at, String text, int color) {}
    record Frame(List<Segment> segments, List<Vec3> tracers, int tracerColor, List<Label> labels, float weight) {}
    private record Quad(float[] xy, int color, float depth) {}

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
        // The HUD is extracted before the world is drawn, so build this frame's matrices the same way renderLevel will,
        // including hurt shake and view bobbing; otherwise boxes lag and sway while walking.
        var camera = mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
        if (camera == null || !camera.initialized || camera.projectionMatrix == null || camera.viewRotationMatrix == null) return;
        Matrix4f projection = new Matrix4f(camera.projectionMatrix);
        var bob = new PoseStack();
        var renderer = (GameRendererBob) mc.gameRenderer;
        renderer.lumafind$bobHurt(camera, bob);
        if (mc.options.bobView().get()) renderer.lumafind$bobView(camera, bob);
        projection.mul(bob.last().pose());
        Vec3 eye = camera.pos;
        int w = g.guiWidth(), h = g.guiHeight();
        var p = new Projector(new Matrix4f(camera.viewRotationMatrix), projection, eye, w, h);

        var quads = new ArrayList<Quad>();
        for (var s : f.segments()) p.beam(s, quads);
        if (!quads.isEmpty()) {
            quads.sort(Comparator.comparingDouble(Quad::depth)); // most negative view z = farthest, drawn first
            ((GuiGraphicsState) g).lumafind$guiRenderState().addGuiElement(new Quads(quads, new ScreenRectangle(0, 0, w, h)));
        }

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

    /** Arbitrary coloured screen quads in one GUI element. */
    private record Quads(List<Quad> quads, ScreenRectangle bounds) implements GuiElementRenderState {
        private static final Matrix3x2f IDENTITY = new Matrix3x2f();

        @Override
        public void buildVertices(VertexConsumer out) {
            for (var q : quads) {
                var xy = q.xy();
                for (int i = 0; i < 4; i++) out.addVertexWith2DPose(IDENTITY, xy[i * 2], xy[i * 2 + 1]).setColor(q.color());
            }
        }

        @Override public RenderPipeline pipeline() { return RenderPipelines.GUI; }
        @Override public TextureSetup textureSetup() { return TextureSetup.noTexture(); }
        @Override public ScreenRectangle scissorArea() { return null; }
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

        void beam(Segment s, List<Quad> out) {
            // Cut the edge where it passes behind the camera so the visible part still gets drawn.
            Vec3 a = s.a(), b = s.b();
            float limit = -(NEAR + (float) s.width() + .02f);
            float za = toView(a).z, zb = toView(b).z;
            if (za > limit && zb > limit) return;
            if (za > limit) a = b.add(a.subtract(b).scale((limit - zb) / (za - zb)));
            else if (zb > limit) b = a.add(b.subtract(a).scale((limit - za) / (zb - za)));
            new OutlineGeometry.Edge(a, b).beam(s.width(), face -> {
                if (!face.faces(eye)) return;
                Vec3[] corners = {face.a(), face.b(), face.c(), face.d()};
                float[] xy = new float[8];
                float depth = 0;
                for (int i = 0; i < 4; i++) {
                    var v = toView(corners[i]);
                    if (v.z > -NEAR) return;
                    var sc = screen(v);
                    if (sc == null || Math.abs(sc[0]) > 1e5 || Math.abs(sc[1]) > 1e5) return;
                    xy[i * 2] = sc[0];
                    xy[i * 2 + 1] = sc[1];
                    depth += v.z;
                }
                // Same winding as vanilla rectangles (negative signed area with y down), in case the pipeline culls.
                float area = 0;
                for (int i = 0; i < 4; i++) {
                    int j = (i + 1) % 4;
                    area += xy[i * 2] * xy[j * 2 + 1] - xy[j * 2] * xy[i * 2 + 1];
                }
                if (area > 0) xy = new float[]{xy[6], xy[7], xy[4], xy[5], xy[2], xy[3], xy[0], xy[1]};
                out.add(new Quad(xy, OutlineGeometry.beamColor(s.color(), face.side()), depth / 4));
            });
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
