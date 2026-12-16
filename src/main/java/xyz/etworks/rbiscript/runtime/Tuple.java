package xyz.etworks.rbiscript.runtime;

import java.util.List;

/** {@code (a, b)}: a fixed, read-only group of values. */
public record Tuple(List<Object> items) {
}
