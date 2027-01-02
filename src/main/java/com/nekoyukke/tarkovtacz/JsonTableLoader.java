package com.nekoyukke.tarkovtacz;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Shared lifecycle for the config JSON tables (magazine_names.json,
 * item_sizes.json): load from file (writing the bundled default first
 * if absent), degrade to an empty fallback table on any error (never
 * a stale or half-parsed table), accept a server-synced table on the
 * client while remembering the local one, and restore the local table
 * after disconnecting. The wire format is unchanged (one UTF string),
 * so this refactor does not change the network protocol.
 *
 * AmmoTypes keeps its own loader: it additionally migrates/merges
 * default definitions into the user file, which these tables do not.
 */
public final class JsonTableLoader<T> {
    private final String fileLabel;
    private final String fallbackNote;
    private final int maxJsonBytes;
    private final T empty;
    private final Function<String, T> parser;
    private final Supplier<String> defaultJson;
    private final Runnable onChange;

    private volatile T table;
    private volatile String sourceJson;
    private volatile Path configFile;
    private volatile T localTable;
    private volatile String localJson;
    private volatile boolean serverApplied;

    public JsonTableLoader(String fileLabel, String fallbackNote, int maxJsonBytes,
                           T empty, Function<String, T> parser,
                           Supplier<String> defaultJson, Runnable onChange) {
        this.fileLabel = fileLabel;
        this.fallbackNote = fallbackNote;
        this.maxJsonBytes = maxJsonBytes;
        this.empty = empty;
        this.parser = parser;
        this.defaultJson = defaultJson;
        this.onChange = onChange == null ? () -> {} : onChange;
        this.table = empty;
    }

    public T table() { return table; }
    public String sourceJson() { return sourceJson; }
    public Path configFile() { return configFile; }

    /** Bundled default JSON from a classpath resource, or a stub. */
    public static String bundledDefault(Class<?> anchor, String resource, String stub) {
        try (InputStream in = anchor.getResourceAsStream(resource)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {}
        return stub;
    }

    /** Replace the active table from JSON. On error the table degrades
     *  to the empty fallback and the error message is returned. */
    public synchronized String replaceFromJson(String json) {
        onChange.run();
        if (json == null || json.getBytes(StandardCharsets.UTF_8).length > maxJsonBytes) {
            table = empty; sourceJson = null;
            return fileLabel + " too large (max " + maxJsonBytes + " bytes); " + fallbackNote;
        }
        try {
            table = parser.apply(json);
            sourceJson = json;
            return null;
        } catch (IllegalArgumentException | StackOverflowError e) {
            table = empty; sourceJson = null;
            return "invalid " + fileLabel + "; " + fallbackNote;
        }
    }

    /** Load (writing the bundled default first if absent). Error or null. */
    public synchronized String loadFromFile(Path file) {
        configFile = file;
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, defaultJson.get());
            }
            String err = Files.size(file) > maxJsonBytes
                ? replaceFromJson(null)
                : replaceFromJson(Files.readString(file));
            localTable = table; localJson = sourceJson; serverApplied = false;
            return err;
        } catch (IOException e) {
            onChange.run();
            table = empty; sourceJson = null;
            localTable = table; localJson = null; serverApplied = false;
            return "cannot read " + file + ": " + e.getMessage() + "; " + fallbackNote;
        }
    }

    /** Apply a server-synced table on the client, remembering the local one. */
    public synchronized String applyServerJson(String json) {
        if (!serverApplied) { localTable = table; localJson = sourceJson; }
        String err = replaceFromJson(json);
        serverApplied = true;
        return err;
    }

    /** Restore the local table after disconnecting from a server. */
    public synchronized void restoreLocal() {
        if (!serverApplied) return;
        serverApplied = false;
        onChange.run();
        if (localTable != null) {
            table = localTable; sourceJson = localJson;
        } else if (configFile != null) {
            loadFromFile(configFile);
        }
    }

    public synchronized void ensureLoaded(Path file) {
        loadFromFile(file);
    }
}
