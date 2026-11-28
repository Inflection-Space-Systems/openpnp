package org.openpnp.telemetry;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

import org.pmw.tinylog.Logger;

/**
 * Appends every event to a file, one JSON object per line. A new file is started each time the
 * log is opened, named for the moment it was opened.
 */
public class TelemetryFileLog implements Consumer<TelemetryEvent>, AutoCloseable {
    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").withZone(ZoneId.systemDefault());

    private final File file;
    private BufferedWriter writer;
    private boolean failed = false;

    public TelemetryFileLog(File directory, Instant openedAt) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Cannot create the telemetry directory " + directory);
        }
        File candidate = new File(directory, "telemetry_" + FILE_TIME.format(openedAt) + ".jsonl");
        for (int i = 2; candidate.exists(); i++) {
            candidate = new File(directory,
                    "telemetry_" + FILE_TIME.format(openedAt) + "_" + i + ".jsonl");
        }
        this.file = candidate;
        this.writer = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8);
    }

    public File getFile() {
        return file;
    }

    @Override
    public synchronized void accept(TelemetryEvent event) {
        if (writer == null || failed) {
            return;
        }
        try {
            writer.write(event.toJson());
            writer.write('\n');
            // Flushed per event: the rate is a few a second at most, and the last events before
            // a crash are the ones most wanted.
            writer.flush();
        }
        catch (IOException e) {
            // Reported once; a full disk would otherwise fill the application log too.
            failed = true;
            Logger.error(e, "Telemetry log {} can no longer be written; logging has stopped", file);
        }
    }

    @Override
    public synchronized void close() {
        if (writer == null) {
            return;
        }
        try {
            writer.close();
        }
        catch (IOException e) {
            Logger.warn(e, "Telemetry log {} did not close cleanly", file);
        }
        writer = null;
    }
}
