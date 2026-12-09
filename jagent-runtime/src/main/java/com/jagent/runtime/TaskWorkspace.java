package com.jagent.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Task workspace: per-task directories for agent products and checkpoint files.
 *
 * <p>Layout: {@code <root>/<taskId>/checkpoint.json}. The directory is created
 * idempotently (safe across processes writing the same task). Checkpoints hold the
 * latest {@link RuntimeTask} snapshot for inspection and recovery tooling.
 */
public class TaskWorkspace {

    private final Path root;

    private final ObjectMapper mapper = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    /**
     * @param root workspace root directory (created on demand)
     */
    public TaskWorkspace(final Path root) {
        this.root = root;
    }

    /**
     * Resolve (and create if needed) the task directory.
     *
     * @param taskId task id
     * @return task directory path
     */
    public Path taskDir(final String taskId) {
        final Path dir = root.resolve(taskId);
        try {
            Files.createDirectories(dir);
        } catch (final IOException e) {
            throw new UncheckedIOException("workspace create failed: " + dir, e);
        }
        return dir;
    }

    /**
     * Write the task checkpoint (atomic tmp + move).
     *
     * @param taskId   task id
     * @param snapshot latest task snapshot
     */
    public void saveCheckpoint(final String taskId, final RuntimeTask snapshot) {
        final Path dir = taskDir(taskId);
        final Path tmp = dir.resolve("checkpoint.json.tmp");
        final Path target = dir.resolve("checkpoint.json");
        try {
            Files.writeString(tmp, mapper.writeValueAsString(snapshot));
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (final IOException e) {
            throw new UncheckedIOException("checkpoint write failed: " + target, e);
        }
    }

    /**
     * Workspace root.
     *
     * @return root directory path
     */
    public Path root() {
        return root;
    }
}
