package kz.kaizercore;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The pictures a Bedrock client has (from Mojang's vanilla pack: resources/bedrock_textures.txt), so a Java item
 * gets a picture that exists. Java and Bedrock name many things differently: wheat is a crop block in Java but its
 * Bedrock picture is textures/items/wheat; an enchanting table has only _top / _side / _bottom pictures.
 */
final class BedrockTextures {

    private BedrockTextures() {}

    private static Set<String> files;
    private static Map<String, String> itemNames;

    private static synchronized void load() {
        if (files != null) return;
        Set<String> f = new HashSet<>();
        Map<String, String> n = new HashMap<>();
        try (InputStream in = BedrockTextures.class.getClassLoader().getResourceAsStream("bedrock_textures.txt")) {
            if (in != null) {
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                for (String line; (line = r.readLine()) != null; ) {
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    int eq = line.indexOf('=');
                    if (eq > 0) n.put(line.substring(0, eq), line.substring(eq + 1));
                    else f.add(line);
                }
            }
        } catch (Exception ignored) {
            // no list: callers fall back to the old guess
        }
        files = f;
        itemNames = n;
    }

    /** A Bedrock picture path (no .png) for a Java item / block id ("wheat"), or null when none is known */
    static String of(String key) {
        load();
        if (files.isEmpty()) return null;
        String named = itemNames.get(key);
        if (named != null && files.contains(named)) return named;
        for (String path : new String[]{
                "textures/items/" + key, "textures/blocks/" + key,
                "textures/blocks/" + key + "_top", "textures/blocks/" + key + "_front", "textures/blocks/" + key + "_side"}) {
            if (files.contains(path)) return path;
        }
        return null;
    }

    /** true when a Bedrock client has this picture */
    static boolean exists(String path) {
        load();
        return files.contains(path);
    }
}
