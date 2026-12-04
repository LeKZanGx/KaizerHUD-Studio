package kz.kaizerextension;

import org.geysermc.geyser.api.extension.Extension;
import org.geysermc.geyser.api.extension.ExtensionManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Detects sibling Geyser extensions at startup so KaizerExtension + KaizerCore never duplicate
 * DisplayEntity, ModelEngine, or resource-pack behavior when a server also runs CraftEngine 26.11+,
 * GeyserDisplayEntity, or GeyserModelEngine.
 */
final class ConflictDetector {

    record ScanResult(
            boolean craftEngineBedrock,
            boolean geyserDisplayEntity,
            boolean geyserModelEngine,
            boolean geyserExtras,
            List<String> detectedNames
    ) {
        boolean hasExternalDisplayTranslator() {
            return craftEngineBedrock || geyserDisplayEntity;
        }

        boolean hasExternalModelTranslator() {
            return craftEngineBedrock || geyserModelEngine;
        }
    }

    static ScanResult scan(ExtensionManager manager, Extension self) {
        boolean ce = false;
        boolean gde = false;
        boolean gme = false;
        boolean extras = false;
        List<String> names = new ArrayList<>();

        if (manager != null) {
            for (Extension ext : manager.extensions()) {
                if (ext == self) continue;
                String name = ext.description().name();
                String id = ext.description().id();
                String combined = (name + " " + id).toLowerCase(Locale.ROOT);
                names.add(name);
                if (combined.contains("craftengine")) ce = true;
                if (combined.contains("geyserdisplayentity") || combined.contains("displayentity")) gde = true;
                if (combined.contains("geysermodelengine") || combined.contains("modelengine")) gme = true;
                if (combined.contains("geyserextras")) extras = true;
            }
        }
        return new ScanResult(ce, gde, gme, extras, names);
    }
}
