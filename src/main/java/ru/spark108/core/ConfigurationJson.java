package ru.spark108.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.io.Writer;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class ConfigurationJson {
    static final Gson GSON = builder().create();

    private static GsonBuilder builder() {
        // Store a consistent decimal snapshot. Never expose the mutable backing array.
        return new GsonBuilder().serializeNulls().disableHtmlEscaping()
                .registerTypeAdapter(StackInteger.class, new TypeAdapter<StackInteger>() {
                    @Override
                    public void write(JsonWriter out, StackInteger value) throws IOException {
                        out.value(value.toString());
                    }

                    @Override
                    public StackInteger read(JsonReader in) throws IOException {
                        return new StackInteger(new BigInteger(in.nextString()));
                    }
                }.nullSafe());
    }

    private ConfigurationJson() {
    }

    static JsonElement parse(String text) throws IOException {
        return new Json5Reader(text).read();
    }

    static Path legacyPath(Path file) {
        String name = file.getFileName().toString();
        return file.resolveSibling(name.substring(0, name.length() - ".json5".length()) + ".json");
    }

    /** A deleted .json5 must not restore obsolete grants on the next startup. */
    static void archive(Path legacy) throws IOException {
        String backup = legacy.getFileName() + ".bak";
        for (int i = 0; ; i++) {
            try {
                Files.move(legacy, legacy.resolveSibling(i == 0 ? backup : backup + "." + i));
                return;
            } catch (FileAlreadyExistsException occupied) {
                // Never overwrite an earlier backup.
            }
        }
    }

    static Json5Reader open(Path file) throws IOException {
        ByteBuffer bytes = ByteBuffer.wrap(Files.readAllBytes(file));
        return new Json5Reader(StandardCharsets.UTF_8.newDecoder().decode(bytes).toString());
    }

    static JsonObject read(Path file) throws IOException {
        return open(file).readObject();
    }

    static void write(Path file, String document, boolean create) throws IOException {
        Path directory = Files.createDirectories(file.getParent());
        Path temporaryFile = Files.createTempFile(directory, ".spark108-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temporaryFile, StandardCharsets.UTF_8)) {
                writer.write(document);
                writer.write('\n');
            }
            if (create) {
                // A concurrent migration or manual creation must never be overwritten.
                Files.move(temporaryFile, file);
                return;
            }
            try {
                Files.move(temporaryFile, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporaryFile, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temporaryFile);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }
}
