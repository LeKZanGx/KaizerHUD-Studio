package kz.kaizercore.api.addon;

import java.util.List;

/**
 * Metadata parsed from an addon's {@code addon.yml}.
 */
public record AddonDescription(
        String id,
        String name,
        String version,
        String mainClass,
        String author,
        String description,
        String apiVersion,
        List<String> depend,
        List<String> softDepend
) {
    public AddonDescription {
        id = id == null ? "" : id.trim().toLowerCase(java.util.Locale.ROOT);
        name = (name == null || name.isBlank()) ? id : name.trim();
        version = (version == null || version.isBlank()) ? "1.0.0" : version.trim();
        mainClass = mainClass == null ? "" : mainClass.trim();
        author = author == null ? "" : author.trim();
        description = description == null ? "" : description.trim();
        apiVersion = (apiVersion == null || apiVersion.isBlank()) ? "1.2" : apiVersion.trim();
        depend = depend == null ? List.of() : List.copyOf(depend);
        softDepend = softDepend == null ? List.of() : List.copyOf(softDepend);
    }
}
