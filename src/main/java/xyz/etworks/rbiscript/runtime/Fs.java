package xyz.etworks.rbiscript.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/** File helpers shared by the fs module and path methods. Writes go to a temporary file first, then replace. */
public final class Fs {

    private Fs() {
    }

    public static Path path(Interpreter in, Object v) {
        if (v instanceof RPath p) return p.path();
        if (v instanceof String s) {
            Path p = RPath.of(s).path();
            return p.isAbsolute() ? p : in.cwd.resolve(p).normalize();
        }
        throw RbisException.type("Expected a path or a string, not " + Values.typeName(v) + ".");
    }

    public static void write(Path p, String text, boolean append) {
        try {
            if (Caps.limited()) Caps.write(p); // name the file itself if it isn't allowed, not the temporary one
            if (p.getParent() != null) Disk.createDirectories(p.getParent());
            if (append) {
                Disk.writeString(p, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                return;
            }
            Path tmp = p.resolveSibling(p.getFileName() + ".tmp-rbis");
            Disk.writeString(tmp, text, StandardCharsets.UTF_8);
            try {
                Disk.move(tmp, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Disk.move(tmp, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw Methods.io(p, e);
        }
    }

    public static boolean delete(Path p, boolean recursive) {
        try {
            if (!Disk.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
            if (Disk.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS) && recursive) {
                try (Stream<Path> walk = Disk.walk(p)) {
                    for (Path q : walk.sorted(Comparator.reverseOrder()).toList()) Disk.delete(q);
                }
                return true;
            }
            Disk.delete(p);
            return true;
        } catch (java.nio.file.DirectoryNotEmptyException e) {
            throw RbisException.of("IOError", p + " isn't empty.").error.hint("Pass recursive: true to delete everything in it.").raise();
        } catch (IOException e) {
            throw Methods.io(p, e);
        }
    }

    public static List<Object> list(Path dir) {
        try (Stream<Path> s = Disk.list(dir)) {
            List<Object> out = new ArrayList<>();
            for (Path p : s.sorted().toList()) out.add(new RPath(p));
            return out;
        } catch (IOException e) {
            throw Methods.io(dir, e);
        }
    }

    /** Files under {@code dir} whose relative path matches a glob such as "*.rbis" (use ** to match any depth). */
    public static List<Object> glob(Path dir, String pattern) {
        PathMatcher m = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        List<Object> out = new ArrayList<>();
        try {
            Disk.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (m.matches(dir.relativize(file))) out.add(new RPath(file));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw Methods.io(dir, e);
        }
        out.sort((a, b) -> a.toString().compareTo(b.toString()));
        return out;
    }

    /** Every file under {@code dir}, as tables with path, size and modified (skipping what can't be read). */
    public static List<Object> walk(Path dir) {
        List<Object> out = new ArrayList<>();
        try {
            Disk.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    RTable t = new RTable();
                    t.put("path", new RPath(file));
                    t.put("name", file.getFileName().toString());
                    t.put("size", new Quantity(attrs.size(), "bytes", true));
                    t.put("bytes", attrs.size());
                    t.put("modified", attrs.lastModifiedTime().toString());
                    out.add(t);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw Methods.io(dir, e);
        }
        return out;
    }

    public static String sha256(Path p) {
        try (InputStream in = Disk.newInputStream(p)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return HexFormat.of().formatHex(md.digest());
        } catch (IOException e) {
            throw Methods.io(p, e);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
