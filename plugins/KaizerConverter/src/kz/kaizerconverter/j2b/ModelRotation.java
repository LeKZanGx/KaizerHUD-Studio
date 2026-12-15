package kz.kaizerconverter.j2b;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Java model element rotation in either format, as the classic {@code axis} + {@code angle} pair.
 *
 * <ul>
 *   <li>classic: {@code {"origin", "axis": "x", "angle": 22.5, "rescale"}}</li>
 *   <li>26.x: {@code {"origin", "x": 22.5, "y": 0, "z": 0}} (Nexo writes every pack this way)</li>
 * </ul>
 * The newer format names the angle per axis with the same sign as {@code axis} + {@code angle}. Every
 * pack seen so far turns one axis per element; when several are non-zero the largest one is kept,
 * which is close but not exact. Mirrors {@code parse_element_rotation} in the Desktop app
 * ({@code src-tauri/src/j2b/model.rs}).
 */
public final class ModelRotation {

    private ModelRotation() {}

    /** {@code rot} itself when it already has {@code axis}/{@code angle}, otherwise a copy that does. */
    public static JsonObject classic(JsonObject rot) {
        if (rot == null || rot.has("axis") || rot.has("angle")) return rot;
        String axis = "y";
        double angle = 0.0;
        for (String a : new String[]{"x", "y", "z"}) {
            JsonElement v = rot.get(a);
            if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) continue;
            double d = v.getAsDouble();
            if (Math.abs(d) > Math.abs(angle)) {
                angle = d;
                axis = a;
            }
        }
        JsonObject out = rot.deepCopy();
        out.addProperty("axis", axis);
        out.addProperty("angle", angle);
        return out;
    }
}
