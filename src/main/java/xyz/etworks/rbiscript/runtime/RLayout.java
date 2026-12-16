package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A {@code layout}: C-style placement of fields in native memory. Fields are aligned to their size (as a C compiler
 * would) unless the layout is {@code packed}; the whole is padded to its largest alignment. {@code Name.new()}
 * allocates one, {@code Name.at(ptr)} reads memory that's already there, and the fields read and write that memory.
 */
public final class RLayout {
    public final String name;
    public final boolean packed;
    public final List<Field> fields = new ArrayList<>();
    public final long size;
    public final long align;

    public record Field(String name, String type, int count, long offset, long elem, List<Bits> bits) {
    }

    public record Bits(String name, int shift, int width) {
    }

    RLayout(Node.Layout decl) {
        this.name = decl.name();
        this.packed = decl.packed();
        long off = 0, maxAlign = 1;
        java.util.Set<String> names = new java.util.HashSet<>();
        for (Node.LayoutField f : decl.fields()) {
            long elem = Ffi.sizeOf(f.type());
            long al = packed ? 1 : elem;
            if (off % al != 0) off += al - off % al;
            List<Bits> bits = new ArrayList<>();
            int shift = 0;
            for (Node.BitField b : f.bits()) {
                if (b.width() <= 0) throw RbisException.value("layout " + name + ": bit field " + b.name() + " needs at least 1 bit.");
                bits.add(new Bits(b.name(), shift, b.width()));
                shift += b.width();
                if (!names.add(b.name())) throw RbisException.value("layout " + name + ": two fields are called " + b.name() + ".");
            }
            if (shift > elem * 8) {
                throw RbisException.value("layout " + name + ": the bit fields of " + f.name() + " need " + shift + " bits, but a "
                        + f.type() + " has " + elem * 8 + ".");
            }
            if (!names.add(f.name())) throw RbisException.value("layout " + name + ": two fields are called " + f.name() + ".");
            fields.add(new Field(f.name(), f.type(), f.count(), off, elem, bits));
            off += elem * f.count();
            maxAlign = Math.max(maxAlign, al);
        }
        if (off % maxAlign != 0) off += maxAlign - off % maxAlign;
        this.size = off;
        this.align = maxAlign;
    }

    @Override
    public String toString() {
        return "<layout " + name + ", " + size + " bytes>";
    }

    Field field(String n) {
        for (Field f : fields) if (f.name().equals(n)) return f;
        return null;
    }

    Object[] bit(String n) {
        for (Field f : fields) for (Bits b : f.bits()) if (b.name().equals(n)) return new Object[]{f, b};
        return null;
    }

    /** One layout's worth of memory: its fields read and write the bytes at {@code ptr}. */
    public record View(RLayout layout, RPointer ptr) {
        @Override
        public String toString() {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Field f : layout.fields) {
                if (f.bits().isEmpty()) m.put(f.name(), read(f));
                else for (Bits b : f.bits()) m.put(b.name(), readBits(f, b));
            }
            StringBuilder sb = new StringBuilder(layout.name).append(" @ 0x").append(Long.toHexString(ptr.address())).append(" { ");
            boolean first = true;
            for (var e : m.entrySet()) {
                if (!first) sb.append(", ");
                first = false;
                sb.append(e.getKey()).append(": ").append(Values.repr(e.getValue()));
            }
            return sb.append(" }").toString();
        }

        RPointer at(Field f, long i) {
            return new RPointer(ptr.address() + f.offset() + i * f.elem(), f.type(), true);
        }

        Object read(Field f) {
            if (f.count() == 1) return Ffi.read(at(f, 0), f.type());
            if (f.type().equals("char")) { // char[n]: a C string, up to its NUL
                byte[] b = Ffi.bytes(at(f, 0), f.count());
                int n = 0;
                while (n < b.length && b[n] != 0) n++;
                return new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8);
            }
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < f.count(); i++) out.add(Ffi.read(at(f, i), f.type()));
            return out;
        }

        void write(Field f, Object v) {
            if (f.count() == 1) {
                Ffi.write(at(f, 0), f.type(), v);
                return;
            }
            List<Object> items = v instanceof String s ? bytesOf(s, f.type().equals("char") ? f.count() - 1 : f.count())
                    : Methods.toList(Interpreter.current(), v, layout.name + "." + f.name());
            if (items.size() > f.count()) {
                throw RbisException.value(layout.name + "." + f.name() + " holds " + f.count() + " items, not " + items.size() + ".");
            }
            for (int i = 0; i < f.count(); i++) Ffi.write(at(f, i), f.type(), i < items.size() ? items.get(i) : 0L);
        }

        private static List<Object> bytesOf(String s, int max) {
            List<Object> out = new ArrayList<>();
            for (byte b : s.getBytes(java.nio.charset.StandardCharsets.UTF_8)) out.add((long) (b & 0xFF));
            if (out.size() > max) throw RbisException.value("\"" + s + "\" is " + out.size() + " bytes; the field holds " + max + ".");
            return out;
        }

        Object readBits(Field f, Bits b) {
            long v = Types.toLong(Ffi.read(at(f, 0), f.type()));
            return (v >>> b.shift()) & ((1L << b.width()) - 1);
        }

        void writeBits(Field f, Bits b, Object value) {
            long x = Types.toLong(value);
            long mask = (1L << b.width()) - 1;
            if (x < 0 || x > mask) throw RbisException.value(layout.name + "." + b.name() + " is " + b.width() + " bit" + (b.width() == 1 ? "" : "s")
                    + ", so it holds 0 to " + mask + ", not " + x + ".");
            long v = Types.toLong(Ffi.read(at(f, 0), f.type()));
            v = (v & ~(mask << b.shift())) | (x << b.shift());
            Ffi.write(at(f, 0), f.type(), v);
        }

        Object member(String n) {
            if (n.equals("ptr")) return ptr;
            if (n.equals("layout")) return layout;
            if (n.equals("free")) return new NativeFn("free", a -> {
                Ffi.free(ptr);
                return null;
            });
            if (n.equals("to_table")) return new NativeFn("to_table", a -> {
                RTable t = new RTable();
                for (Field f : layout.fields) {
                    if (f.bits().isEmpty()) t.put(f.name(), read(f));
                    else for (Bits b : f.bits()) t.put(b.name(), readBits(f, b));
                }
                return t;
            });
            Field f = layout.field(n);
            if (f != null) return read(f);
            Object[] bf = layout.bit(n);
            if (bf != null) return readBits((Field) bf[0], (Bits) bf[1]);
            return Methods.NONE;
        }

        boolean set(String n, Object v) {
            Field f = layout.field(n);
            if (f != null) {
                write(f, v);
                return true;
            }
            Object[] bf = layout.bit(n);
            if (bf != null) {
                writeBits((Field) bf[0], (Bits) bf[1], v);
                return true;
            }
            return false;
        }
    }

    /** Name.size, Name.new(), Name.at(ptr), Name.offset_of("field"), Name.fields(). */
    Object member(Interpreter in, String n) {
        return switch (n) {
            case "size" -> size;
            case "align" -> align;
            case "name" -> name;
            case "new" -> new NativeFn("new", a -> { // Point.new() or Point.new(x: 1, y: 2)
                Caps.nativeCode(name + ".new()");
                View v = new View(this, Ffi.alloc(size, "u8"));
                for (var e : a.named.entrySet()) {
                    if (!v.set(e.getKey(), e.getValue())) throw RbisException.of("NameError", "layout " + name + " has no field " + e.getKey() + ".");
                }
                return v;
            });
            case "at" -> new NativeFn("at", a -> { // memory that's already there: Stat.at(ptr)
                if (!(a.get(0) instanceof RPointer p)) throw RbisException.type(name + ".at() takes a pointer.");
                if (Ffi.known(p, size)) return new View(this, p);
                in.needUnsafe(name + ".at() on memory rbis didn't allocate");
                Caps.nativeCode(name + ".at()");
                Ffi.view(p, size);
                return new View(this, p);
            });
            case "offset_of" -> new NativeFn("offset_of", a -> {
                Field f = field(a.str(0));
                if (f == null) throw RbisException.of("NameError", "layout " + name + " has no field " + a.str(0) + ".");
                return f.offset();
            });
            case "fields" -> new NativeFn("fields", a -> {
                List<Object> out = new ArrayList<>();
                for (Field f : fields) {
                    RTable t = new RTable();
                    t.put("name", f.name());
                    t.put("type", f.type() + (f.count() > 1 ? "[" + f.count() + "]" : ""));
                    t.put("offset", f.offset());
                    t.put("size", f.elem() * f.count());
                    if (!f.bits().isEmpty()) {
                        RTable bt = new RTable();
                        for (Bits b : f.bits()) bt.put(b.name(), b.width());
                        t.put("bits", bt);
                    }
                    out.add(t);
                }
                return out;
            });
            default -> Methods.NONE;
        };
    }
}
