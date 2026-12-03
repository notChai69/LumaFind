package dev.grach.lumafind;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.util.Mth;

import java.nio.file.Files;
import java.nio.file.Path;

final class FinderSettings {
    enum Treatment { OUTLINE, FILL, BOTH }

    static final int[] COLORS = {0x66ebbe, 0x79baff, 0xe8a6ff, 0xffbf77, 0xff839b, 0xc3ef8c, 0xffffff};
    static final int UNLIMITED = 0;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** Item being searched for: "minecraft:diamond" or "enchanted_book/minecraft:sharpness"; null = off. */
    String target;
    int color = 0x66ebbe;
    Treatment treatment = Treatment.BOTH;
    int opacity = 85;
    int weight = 2;
    boolean tracers = true;
    boolean labels = true;
    /** Max distance in blocks, 0 = unlimited. */
    int maxDistance = UNLIMITED;
    /** Recently searched items, newest first. */
    java.util.List<String> recent = new java.util.ArrayList<>();

    static FinderSettings read(Path path) {
        FinderSettings s = null;
        try {
            if (Files.isRegularFile(path)) s = GSON.fromJson(Files.readString(path), FinderSettings.class);
        } catch (Exception e) {
            LumaFind.LOG.warn("Unable to read LumaFind settings", e);
        }
        if (s == null) s = new FinderSettings();
        s.validate();
        return s;
    }

    void validate() {
        if (treatment == null) treatment = Treatment.BOTH;
        if (target != null && target.isBlank()) target = null;
        color &= 0xffffff;
        opacity = Mth.clamp(opacity, 20, 100);
        weight = Mth.clamp(weight, 1, 4);
        maxDistance = Mth.clamp(maxDistance, 0, 4096);
        if (recent == null) recent = new java.util.ArrayList<>();
        recent.removeIf(k -> k == null || k.isBlank());
        while (recent.size() > 6) recent.removeLast();
    }

    void write(Path path) {
        LocalFiles.write(path, GSON.toJson(this));
    }
}
