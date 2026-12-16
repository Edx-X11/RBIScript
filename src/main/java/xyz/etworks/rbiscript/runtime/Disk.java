package xyz.etworks.rbiscript.runtime;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.Charset;
import java.nio.file.CopyOption;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * {@link Files}, with each operation asking {@link Caps} first. Everything in rbis that touches files on a script's
 * behalf goes through here, so {@code rbis --sandbox} and {@code with caps(...)} can't be stepped around. Looking at
 * a file (exists, size, listing) counts as reading it.
 */
public final class Disk {
    private Disk() {
    }

    private static Path r(Path p) {
        if (Caps.limited()) Caps.read(p);
        return p;
    }

    private static Path w(Path p) {
        if (Caps.limited()) Caps.write(p);
        return p;
    }

    // reading
    public static boolean exists(Path p, LinkOption... o) { return Files.exists(r(p), o); }
    public static boolean isDirectory(Path p, LinkOption... o) { return Files.isDirectory(r(p), o); }
    public static boolean isRegularFile(Path p, LinkOption... o) { return Files.isRegularFile(r(p), o); }
    public static boolean isExecutable(Path p) { return Files.isExecutable(r(p)); }
    public static long size(Path p) throws IOException { return Files.size(r(p)); }
    public static FileTime getLastModifiedTime(Path p, LinkOption... o) throws IOException { return Files.getLastModifiedTime(r(p), o); }
    public static String probeContentType(Path p) throws IOException { return Files.probeContentType(r(p)); }
    public static String readString(Path p) throws IOException { return Files.readString(r(p)); }
    public static String readString(Path p, Charset cs) throws IOException { return Files.readString(r(p), cs); }
    public static byte[] readAllBytes(Path p) throws IOException { return Files.readAllBytes(r(p)); }
    public static List<String> readAllLines(Path p) throws IOException { return Files.readAllLines(r(p)); }
    public static List<String> readAllLines(Path p, Charset cs) throws IOException { return Files.readAllLines(r(p), cs); }
    public static BufferedReader newBufferedReader(Path p) throws IOException { return Files.newBufferedReader(r(p)); }
    public static BufferedReader newBufferedReader(Path p, Charset cs) throws IOException { return Files.newBufferedReader(r(p), cs); }
    public static InputStream newInputStream(Path p, OpenOption... o) throws IOException { return Files.newInputStream(r(p), o); }
    public static Stream<Path> list(Path p) throws IOException { return Files.list(r(p)); }
    public static Stream<Path> walk(Path p, FileVisitOption... o) throws IOException { return Files.walk(r(p), o); }
    public static Stream<Path> walk(Path p, int depth, FileVisitOption... o) throws IOException { return Files.walk(r(p), depth, o); }
    public static Path walkFileTree(Path p, FileVisitor<? super Path> v) throws IOException { return Files.walkFileTree(r(p), v); }
    public static Path walkFileTree(Path p, Set<FileVisitOption> o, int depth, FileVisitor<? super Path> v) throws IOException {
        return Files.walkFileTree(r(p), o, depth, v);
    }

    // writing
    public static Path createDirectories(Path p, FileAttribute<?>... a) throws IOException {
        if (Files.isDirectory(p)) return p; // already there: nothing gets written
        return Files.createDirectories(w(p), a);
    }
    public static Path createDirectory(Path p, FileAttribute<?>... a) throws IOException { return Files.createDirectory(w(p), a); }
    public static Path writeString(Path p, CharSequence s, OpenOption... o) throws IOException { return Files.writeString(w(p), s, o); }
    public static Path writeString(Path p, CharSequence s, Charset cs, OpenOption... o) throws IOException { return Files.writeString(w(p), s, cs, o); }
    public static Path write(Path p, byte[] b, OpenOption... o) throws IOException { return Files.write(w(p), b, o); }
    public static Path write(Path p, Iterable<? extends CharSequence> l, OpenOption... o) throws IOException { return Files.write(w(p), l, o); }
    public static Path write(Path p, Iterable<? extends CharSequence> l, Charset cs, OpenOption... o) throws IOException { return Files.write(w(p), l, cs, o); }
    public static BufferedWriter newBufferedWriter(Path p, OpenOption... o) throws IOException { return Files.newBufferedWriter(w(p), o); }
    public static BufferedWriter newBufferedWriter(Path p, Charset cs, OpenOption... o) throws IOException { return Files.newBufferedWriter(w(p), cs, o); }
    public static OutputStream newOutputStream(Path p, OpenOption... o) throws IOException { return Files.newOutputStream(w(p), o); }
    public static boolean deleteIfExists(Path p) throws IOException { return Files.deleteIfExists(w(p)); }
    public static void delete(Path p) throws IOException { Files.delete(w(p)); }
    public static Path setLastModifiedTime(Path p, FileTime t) throws IOException { return Files.setLastModifiedTime(w(p), t); }
    public static Path move(Path from, Path to, CopyOption... o) throws IOException { return Files.move(w(from), w(to), o); }
    public static Path copy(Path from, Path to, CopyOption... o) throws IOException { return Files.copy(r(from), w(to), o); }
    public static long copy(InputStream in, Path to, CopyOption... o) throws IOException { return Files.copy(in, w(to), o); }
    public static long copy(Path from, OutputStream out) throws IOException { return Files.copy(r(from), out); }

    public static Path createTempFile(String prefix, String suffix, FileAttribute<?>... a) throws IOException {
        w(Path.of(System.getProperty("java.io.tmpdir")).resolve("x"));
        return Files.createTempFile(prefix, suffix, a);
    }

    public static Path createTempFile(Path dir, String prefix, String suffix, FileAttribute<?>... a) throws IOException {
        w(dir.resolve("x"));
        return Files.createTempFile(dir, prefix, suffix, a);
    }

    public static Path createTempDirectory(String prefix, FileAttribute<?>... a) throws IOException {
        w(Path.of(System.getProperty("java.io.tmpdir")).resolve("x"));
        return Files.createTempDirectory(prefix, a);
    }

    public static Path createTempDirectory(Path dir, String prefix, FileAttribute<?>... a) throws IOException {
        w(dir.resolve("x"));
        return Files.createTempDirectory(dir, prefix, a);
    }

    public static SeekableByteChannel newByteChannel(Path p, OpenOption... o) throws IOException {
        return Files.newByteChannel(writes(o) ? w(p) : r(p), o);
    }

    public static SeekableByteChannel newByteChannel(Path p, Set<? extends OpenOption> o, FileAttribute<?>... a) throws IOException {
        return Files.newByteChannel(writes(o.toArray(new OpenOption[0])) ? w(p) : r(p), o, a);
    }

    private static boolean writes(OpenOption... o) {
        for (OpenOption x : o) {
            if (x == StandardOpenOption.WRITE || x == StandardOpenOption.APPEND || x == StandardOpenOption.CREATE
                    || x == StandardOpenOption.CREATE_NEW || x == StandardOpenOption.TRUNCATE_EXISTING) return true;
        }
        return false;
    }
}
