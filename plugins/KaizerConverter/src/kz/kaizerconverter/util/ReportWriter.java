package kz.kaizerconverter.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Rainbow-inspired conversion report collector that writes a clean {@code report.txt}
 * detailing converted assets, skipped items, and missing texture warnings.
 */
public final class ReportWriter {

    private final String title;
    private final List<String> info = Collections.synchronizedList(new ArrayList<>());
    private final List<String> warnings = Collections.synchronizedList(new ArrayList<>());
    private final List<String> errors = Collections.synchronizedList(new ArrayList<>());
    private final long startedMs = System.currentTimeMillis();

    public ReportWriter(String title) {
        this.title = title;
    }

    public void info(String line) {
        info.add(line);
    }

    public void warn(String line) {
        warnings.add(line);
    }

    public void error(String line) {
        errors.add(line);
    }

    public int warningCount() {
        return warnings.size();
    }

    public int errorCount() {
        return errors.size();
    }

    public long elapsedMs() {
        return System.currentTimeMillis() - startedMs;
    }

    public String render() {
        StringBuilder sb = new StringBuilder();
        sb.append("================================================================\n");
        sb.append(" ").append(title).append('\n');
        sb.append(" Generated: ").append(Instant.now()).append(" (").append(elapsedMs()).append(" ms)\n");
        sb.append(" Summary: ").append(info.size()).append(" info, ")
                .append(warnings.size()).append(" warnings, ")
                .append(errors.size()).append(" errors\n");
        sb.append("================================================================\n\n");

        if (!info.isEmpty()) {
            sb.append("[INFO]\n");
            for (String s : info) sb.append("  - ").append(s).append('\n');
            sb.append('\n');
        }
        if (!warnings.isEmpty()) {
            sb.append("[WARNINGS]\n");
            for (String s : warnings) sb.append("  ! ").append(s).append('\n');
            sb.append('\n');
        }
        if (!errors.isEmpty()) {
            sb.append("[ERRORS]\n");
            for (String s : errors) sb.append("  X ").append(s).append('\n');
            sb.append('\n');
        }
        return sb.toString();
    }

    public void writeTo(Path file) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Files.writeString(file, render(), StandardCharsets.UTF_8);
    }
}
