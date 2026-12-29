package com.djhacker.storage;

import com.djhacker.core.ReportBook;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Immutable snapshots, one serial daemon writer, atomic replacement only. */
public interface ReportStore extends AutoCloseable {
    enum SaveState { CLEAN, PENDING, FAILED, PROTECTED }
    record Status(SaveState state, long dirtyRevision, long savedRevision, String messageKey) {}
    record Completion(long revision, boolean saved, String messageKey) {}
    record Loaded(ReportBook.Snapshot snapshot, Status status) {}
    interface FileOps {
        byte[] read(Path target) throws IOException;
        boolean exists(Path target) throws IOException;
        Path createTemporarySibling(Path target) throws IOException;
        void writeAndForce(Path temporary, byte[] utf8) throws IOException;
        void atomicReplace(Path temporary, Path target) throws IOException;
        void removeOwnedTemporary(Path temporary) throws IOException;
    }
    interface Factory { ReportStore open(Path target, FileOps files, ReportJson codec); }
    Loaded load();
    void enqueue(ReportBook.Snapshot immutableSnapshot);
    List<Completion> drainCompletions();
    Status status();
    boolean flush(Duration timeout);
    @Override void close();

    static FileOps nioFileOps() { return new NioFileOps(); }
    static Atomic open(Path target) { return open(target, nioFileOps(), ReportJson.gson()); }
    static Atomic open(Path target, FileOps files, ReportJson codec) { return new Atomic(target, files, codec); }

    /** Performs its single synchronous load at construction; never reopens/unlocks a bad file. */
    final class Atomic implements ReportStore {
        private final Object gate = new Object();
        private final Path target;
        private final FileOps files;
        private final ReportJson codec;
        private final ExecutorService writer;
        private final ConcurrentLinkedQueue<Completion> completions = new ConcurrentLinkedQueue<>();
        private final boolean protectedFile;
        private final Loaded initial;
        private ReportBook.Snapshot latest;
        private long dirtyRevision;
        private long savedRevision;
        private SaveState state;
        private int pendingWrites;
        private boolean accepting = true;
        private boolean timedOut;

        public Atomic(Path target, FileOps files, ReportJson codec) {
            this.target = Objects.requireNonNull(target).toAbsolutePath().normalize();
            this.files = Objects.requireNonNull(files);
            this.codec = Objects.requireNonNull(codec);
            ReportBook.Snapshot loaded = ReportBook.emptySnapshot();
            boolean protect = false;
            try {
                if (files.exists(this.target)) {
                    String text = StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(files.read(this.target))).toString();
                    loaded = copy(codec.decode(text));
                }
            } catch (IOException | RuntimeException invalid) { protect = true; }
            protectedFile = protect;
            latest = loaded;
            dirtyRevision = loaded.revision();
            savedRevision = protect ? -1 : loaded.revision();
            state = protect ? SaveState.PROTECTED : SaveState.CLEAN;
            initial = new Loaded(loaded, statusUnsafe());
            writer = Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "djhacker-report-writer");
                thread.setDaemon(true);
                return thread;
            });
        }
        @Override public Loaded load() { return initial; }
        @Override public void enqueue(ReportBook.Snapshot snapshot) {
            ReportBook.Snapshot immutable = copy(snapshot);
            synchronized (gate) {
                if (!accepting) throw new IllegalStateException("Report store closed");
                if (immutable.revision() < dirtyRevision) return;
                if (immutable.revision() == dirtyRevision) {
                    if (!immutable.scopes().equals(latest.scopes())) throw new IllegalArgumentException("Conflicting revision");
                    if (state == SaveState.CLEAN || state == SaveState.PENDING) return;
                }
                latest = immutable;
                dirtyRevision = immutable.revision();
                timedOut = false;
                if (protectedFile) {
                    completions.add(new Completion(dirtyRevision, false, "djhacker.store.protected"));
                    return;
                }
                state = SaveState.PENDING;
                pendingWrites++;
                try { writer.execute(() -> write(immutable)); }
                catch (RuntimeException rejected) {
                    pendingWrites--;
                    state = pendingWrites > 0 ? SaveState.PENDING : SaveState.FAILED;
                    completions.add(new Completion(immutable.revision(), false, "djhacker.store.failed"));
                    gate.notifyAll();
                }
            }
        }
        /** Explicit retry only; failures are not resubmitted by flush, completion drain or a tick. */
        public void retry() {
            ReportBook.Snapshot immutable;
            synchronized (gate) { immutable = latest; }
            enqueue(immutable);
        }
        private void write(ReportBook.Snapshot immutable) {
            Path temporary = null;
            boolean cleanup = false;
            boolean saved = false;
            try {
                byte[] bytes = codec.encode(immutable).getBytes(StandardCharsets.UTF_8);
                temporary = files.createTemporarySibling(target).toAbsolutePath().normalize();
                if (temporary.equals(target) || !Objects.equals(temporary.getParent(), target.getParent())) {
                    throw new IOException("Invalid temporary sibling");
                }
                cleanup = true;
                files.writeAndForce(temporary, bytes);
                files.atomicReplace(temporary, target);
                saved = true;
            } catch (IOException | RuntimeException failure) {
                // Keep the old target and immutable latest memory; no delete/non-atomic fallback.
            } finally {
                if (cleanup) try { files.removeOwnedTemporary(temporary); }
                catch (IOException | RuntimeException ignored) { /* Only our own temporary was attempted. */ }
                synchronized (gate) {
                    pendingWrites--;
                    if (saved) savedRevision = Math.max(savedRevision, immutable.revision());
                    state = pendingWrites > 0 ? SaveState.PENDING
                            : saved && savedRevision >= dirtyRevision ? SaveState.CLEAN : SaveState.FAILED;
                    if (state == SaveState.CLEAN) timedOut = false;
                    completions.add(new Completion(immutable.revision(), saved,
                            saved ? "djhacker.store.clean" : "djhacker.store.failed"));
                    gate.notifyAll();
                }
            }
        }
        @Override public List<Completion> drainCompletions() {
            List<Completion> result = new ArrayList<>();
            Completion completion;
            while ((completion = completions.poll()) != null) result.add(completion);
            return List.copyOf(result);
        }
        @Override public Status status() { synchronized (gate) { return statusUnsafe(); } }
        private Status statusUnsafe() {
            String key = switch (state) {
                case CLEAN -> "djhacker.store.clean";
                case PENDING -> timedOut ? "djhacker.store.flush_timeout" : "djhacker.store.pending";
                case FAILED -> "djhacker.store.failed";
                case PROTECTED -> "djhacker.store.protected";
            };
            return new Status(state, dirtyRevision, savedRevision, key);
        }
        @Override public boolean flush(Duration timeout) {
            Objects.requireNonNull(timeout);
            if (timeout.isNegative()) throw new IllegalArgumentException("Negative flush timeout");
            long budget;
            try { budget = timeout.toNanos(); }
            catch (ArithmeticException overflow) { budget = Long.MAX_VALUE; }
            long started = System.nanoTime();
            synchronized (gate) {
                while (pendingWrites > 0) {
                    long remaining = budget - (System.nanoTime() - started);
                    if (remaining <= 0) { timedOut = true; return false; }
                    try { TimeUnit.NANOSECONDS.timedWait(gate, remaining); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return false; }
                }
                return state == SaveState.CLEAN && savedRevision >= dirtyRevision;
            }
        }
        /** Stop accepting first; drain at most five seconds. A blocked writer remains daemon-owned. */
        @Override public void close() { close(Duration.ofSeconds(5)); }
        public boolean close(Duration timeout) {
            synchronized (gate) {
                accepting = false;
                writer.shutdown();
            }
            return flush(timeout);
        }
        private static ReportBook.Snapshot copy(ReportBook.Snapshot source) {
            Objects.requireNonNull(source);
            return new ReportBook.Snapshot(source.revision(), source.scopes());
        }
    }

    /** Tracks exactly the temporary paths created by this FileOps instance, never glob-deletes. */
    final class NioFileOps implements FileOps {
        private final Set<Path> owned = ConcurrentHashMap.newKeySet();
        @Override public byte[] read(Path target) throws IOException { return Files.readAllBytes(target); }
        @Override public boolean exists(Path target) throws IOException {
            try { Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); return true; }
            catch (NoSuchFileException missing) { return false; }
        }
        @Override public Path createTemporarySibling(Path target) throws IOException {
            Path parent = target.toAbsolutePath().normalize().getParent();
            if (parent == null) throw new IOException("Missing target parent");
            Files.createDirectories(parent);
            Path temporary = Files.createTempFile(parent, ".djhacker-reports-", ".tmp").toAbsolutePath().normalize();
            owned.add(temporary);
            return temporary;
        }
        @Override public void writeAndForce(Path temporary, byte[] utf8) throws IOException {
            requireOwned(temporary);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(utf8);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
        }
        @Override public void atomicReplace(Path temporary, Path target) throws IOException {
            Path source = requireOwned(temporary);
            Path destination = target.toAbsolutePath().normalize();
            if (source.equals(destination) || !Objects.equals(source.getParent(), destination.getParent())) {
                throw new IOException("Invalid atomic destination");
            }
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            owned.remove(source);
        }
        @Override public void removeOwnedTemporary(Path temporary) throws IOException {
            Path path = temporary.toAbsolutePath().normalize();
            if (!owned.contains(path)) return;
            Files.deleteIfExists(path);
            owned.remove(path);
        }
        private Path requireOwned(Path temporary) throws IOException {
            Path path = temporary.toAbsolutePath().normalize();
            if (!owned.contains(path)) throw new IOException("Unowned temporary path");
            return path;
        }
    }
}
