package xyz.etworks.rbiscript.runtime;

/** A raw address ({@code 0xb8000 as *mut u16}). It can be passed around but not read or written on the JVM. */
public record RPointer(long address, String type, boolean mutable) {
    @Override
    public String toString() {
        return "*" + (mutable ? "mut " : "") + type + " @ 0x" + Long.toHexString(address);
    }
}
