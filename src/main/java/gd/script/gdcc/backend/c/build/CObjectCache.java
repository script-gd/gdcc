package gd.script.gdcc.backend.c.build;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/// Content-addressed translation units, shared by the two in-process compilers.
/// The format and fixed inputs are part of the key, not just the directory layout:
/// the same source may produce native objects or LLVM bitcode with incompatible flags.
record CObjectCache(@NotNull String directoryName, @NotNull String extension,
                    @NotNull String format, @NotNull String fixedInputs) {
    // Preserve the v2 document byte for byte. TinyCC does not vary its flags by optimization level.
    static final CObjectCache TINY_CC = new CObjectCache("tcc-obj", ".o", "gdcc-tcc-obj-v2", "-std=c11|obj");
    private static final int KEY_HASH_BYTES = 16;

    static @NotNull CObjectCache justClang(@NotNull List<String> arguments, boolean bitcode) {
        // NUL cannot occur in a native argument; whitespace and newlines can occur in include paths.
        return new CObjectCache("justclang-obj", bitcode ? ".bc" : ".o", "gdcc-justclang-obj-v1",
                (bitcode ? "bitcode" : "obj") + "\0" + String.join("\0", arguments));
    }

    /// Hashes every include directory tree once per round; the results feed [requireKey] via
    /// `includeTreeHashes` so an N-TU round walks each tree exactly once instead of per TU.
    /// Directory symlinks would be followed by the native include search but not by the tree
    /// walk, so their targets' contents could change without changing the hash — reject them
    /// (the caller degrades the round to cacheless) instead of risking a wrong hit. File
    /// symlinks are fine: their target content is hashed.
    static @NotNull List<String> hashIncludeTrees(@NotNull List<Path> includeDirs) throws IOException {
        var hashes = new ArrayList<String>(includeDirs.size());
        for (var includeDir : includeDirs) {
            hashes.add(CContentHash.hashIncludeTree(includeDir.toAbsolutePath().normalize(), true));
        }
        return hashes;
    }

    /// Use the same normalized absolute paths as the native compiler: the input name can be
    /// embedded in the object by `__FILE__`. Include order controls header resolution.
    @NotNull String requireKey(@NotNull Path tuFile, byte @NotNull [] tuContent, @NotNull List<Path> includeDirs,
                               @NotNull List<String> includeTreeHashes, @NotNull String compilerVersion,
                               @NotNull TargetPlatform targetPlatform) throws IOException {
        if (includeDirs.size() != includeTreeHashes.size()) {
            throw new IllegalArgumentException("includeTreeHashes must parallel includeDirs");
        }
        var normalizedTu = tuFile.toAbsolutePath().normalize();
        var document = new StringBuilder();
        document.append("format=").append(format).append('\n');
        document.append("fixed-inputs=").append(fixedInputs).append('\n');
        document.append("target=").append(targetPlatform.name()).append('\n');
        for (var i = 0; i < includeDirs.size(); i++) {
            var dir = includeDirs.get(i).toAbsolutePath().normalize();
            document.append("include[").append(i).append("]=").append(dir).append('\n');
            document.append("include-tree-sha256[").append(i).append("]=").append(includeTreeHashes.get(i)).append('\n');
        }
        document.append("tu-path=").append(normalizedTu).append('\n');
        var digest = CContentHash.newSha256();
        // Every section is length-prefixed: the compiler version and the TU content are
        // multi-line blobs whose boundaries must never blur into the single-line fields.
        CContentHash.updateLengthPrefixed(digest, document.toString().getBytes(StandardCharsets.UTF_8));
        CContentHash.updateLengthPrefixed(digest, compilerVersion.getBytes(StandardCharsets.UTF_8));
        CContentHash.updateLengthPrefixed(digest, tuContent);
        hashTuAdjacentHeaders(digest, normalizedTu);
        return HexFormat.of().formatHex(digest.digest(), 0, KEY_HASH_BYTES);
    }

    /// Quote-includes resolve next to the including file before the `-I` paths, so the TU
    /// directory's top-level headers are compilation inputs that `includeDirs` never cover.
    /// Their sorted names and contents join the key; a read failure degrades the round (the
    /// headers may be generated and simply absent when the TU never quote-includes).
    private static void hashTuAdjacentHeaders(@NotNull MessageDigest digest, @NotNull Path normalizedTu) throws IOException {
        var tuDir = normalizedTu.getParent();
        final List<Path> headers;
        if (tuDir == null || !Files.isDirectory(tuDir)) {
            headers = List.of();
        } else {
            try (var stream = Files.list(tuDir)) {
                headers = stream.filter(path -> Files.isRegularFile(path) && path.getFileName().toString().endsWith(".h"))
                        .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                        .toList();
            }
        }
        CContentHash.updateLengthPrefixed(digest, ("tu-headers-count=" + headers.size() + "\n").getBytes(StandardCharsets.UTF_8));
        for (var header : headers) {
            CContentHash.updateLengthPrefixed(digest, header.getFileName().toString().getBytes(StandardCharsets.UTF_8));
            CContentHash.updateLengthPrefixed(digest, Files.readAllBytes(header));
        }
    }

    /// An empty file is a miss, not a valid input: LLD can silently ignore it.
    @Nullable Path findHit(@NotNull Path cacheRoot, @NotNull String key) {
        var entry = finalPath(cacheRoot, key);
        try {
            return Files.isRegularFile(entry) && Files.isReadable(entry) && Files.size(entry) > 0 ? entry : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    /// Unique same-directory temp name (`<key>.tmp-<random>.<ext>`) for this round's miss output:
    /// the `.o` extension steers libtcc's link-time `guess_filetype` toward the object class,
    /// and the random infix keeps the temp path distinct from the final path and from other
    /// rounds. Creates the cache directory on first use.
    @NotNull Path newTempObjectPath(@NotNull Path cacheRoot, @NotNull String key) throws IOException {
        var directory = Files.createDirectories(objectDirectory(cacheRoot));
        return Files.createTempFile(directory, key + ".tmp-", extension);
    }

    /// Atomically publishes a verified temp object under its content key, replacing any same-key entry
    /// (concurrent writers race last-writer-wins with interchangeable content).
    @NotNull Path publish(@NotNull Path cacheRoot, @NotNull String key, @NotNull Path tempObject) throws IOException {
        var entry = finalPath(cacheRoot, key);
        // An empty input silently loses symbols; a torn input can invalidate the in-process linker.
        try (var file = FileChannel.open(tempObject, StandardOpenOption.WRITE)) {
            if (file.size() == 0) {
                throw new IOException("Empty compiler output: " + tempObject);
            }
            file.force(true);
        }
        Files.move(tempObject, entry, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return entry;
    }

    /// Drops a cached entry after the linker rejected it (poisoning/external tampering), so the
    /// self-heal recompile starts from a clean slot.
    void evict(@NotNull Path cacheRoot, @NotNull String key) throws IOException {
        Files.deleteIfExists(finalPath(cacheRoot, key));
    }

    @NotNull Path objectDirectory(@NotNull Path cacheRoot) {
        return cacheRoot.resolve(directoryName);
    }

    @NotNull Path finalPath(@NotNull Path cacheRoot, @NotNull String key) {
        return objectDirectory(cacheRoot).resolve(key + extension);
    }
}
