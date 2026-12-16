package xyz.etworks.rbiscript.runtime;

import xyz.etworks.rbiscript.lang.Node.*;

import java.util.List;

/** Match arms: does a value fit a pattern, and which names does it bind? */
final class Patterns {

    private Patterns() {
    }

    static boolean match(Interpreter in, Pattern p, Object v, Env env) {
        switch (p) {
            case PWild w -> {
                return true;
            }
            case PLit l -> {
                return Values.equal(v, l.value());
            }
            case PRange r -> {
                if (v == null) return false;
                try {
                    int lo = Values.compare(v, r.from());
                    int hi = Values.compare(v, r.to());
                    return lo >= 0 && (r.inclusive() ? hi <= 0 : hi < 0);
                } catch (RbisException e) {
                    return false;
                }
            }
            case POr o -> {
                for (Pattern opt : o.options()) if (match(in, opt, v, env)) return true;
                return false;
            }
            case PList pl -> {
                if (!(v instanceof List<?> || v instanceof Tuple)) return false;
                List<Object> items = Methods.toList(in, v, "match");
                if (pl.rest() == null ? items.size() != pl.items().size() : items.size() < pl.items().size()) return false;
                for (int i = 0; i < pl.items().size(); i++) if (!match(in, pl.items().get(i), items.get(i), env)) return false;
                if (pl.rest() != null && !pl.rest().equals("_")) {
                    env.define(pl.rest(), new java.util.ArrayList<>(items.subList(pl.items().size(), items.size())));
                }
                return true;
            }
            case PType t -> {
                if (!Types.matches(in, v, t.type(), env)) return false;
                if (!t.bind().equals("_")) env.define(t.bind(), v);
                return true;
            }
            case PName n -> {
                return name(in, n.name(), v, env);
            }
            case PVariant pv -> {
                return variant(in, pv, v, env);
            }
        }
    }

    private static boolean name(Interpreter in, String name, Object v, Env env) {
        // a variant of the value's own enum
        if (v instanceof REnum.Value ev && !name.contains(".")) {
            REnum.Variant var = ev.type().variants.get(name);
            if (var != null) return ev.variant() == var;
        }
        Object known = resolve(name, env);
        if (known instanceof REnum.Value ev) return Values.equal(v, ev);
        if (known instanceof REnum.Variant var) return v instanceof REnum.Value ev && ev.variant() == var;
        if (known instanceof RClass || known instanceof REnum || known instanceof RInterface || known instanceof RTypeAlias) {
            return Types.isInstance(in, v, known);
        }
        if (Character.isUpperCase(name.charAt(0)) || name.contains(".")) {
            if (isBuiltinType(name)) return Types.matches(in, v, new xyz.etworks.rbiscript.lang.TypeRef.Named(name, List.of(), null), env);
            if (known == null && v instanceof REnum.Value ev) {
                throw RbisException.of("NameError", ev.type().name + " has no variant " + name + ".").error
                        .hint("Its variants are: " + String.join(", ", ev.type().variants.keySet())).raise();
            }
            if (known == null) {
                throw RbisException.of("NameError", "Unknown name '" + name + "' in a match pattern.").error
                        .hint("Lowercase names bind the value; capitalised names must be a type, variant or constant.").raise();
            }
            return Values.equal(v, known);
        }
        env.define(name, v);
        return true;
    }

    private static boolean isBuiltinType(String n) {
        return switch (n) {
            case "Int", "Float", "String", "Bool", "List", "Map", "Table", "Symbol", "Path", "Fn", "Tuple", "Range", "Error" -> true;
            default -> RError.PARENTS.containsKey(n);
        };
    }

    private static boolean variant(Interpreter in, PVariant pv, Object v, Env env) {
        if (!(v instanceof REnum.Value ev)) {
            // Error(...) style patterns on error values: IOError(msg)
            if (v instanceof RError e && (e.isA(pv.name()))) {
                if (pv.parts().size() == 1) return match(in, pv.parts().get(0), e.message, env);
                return pv.parts().isEmpty();
            }
            if (v instanceof RObject o && o.cls.isA(pv.name())) {
                List<Object> vals = new java.util.ArrayList<>(o.fields.values());
                if (pv.parts().size() > vals.size()) return false;
                for (int i = 0; i < pv.parts().size(); i++) if (!match(in, pv.parts().get(i), vals.get(i), env)) return false;
                return true;
            }
            return false;
        }
        String short_ = pv.name().contains(".") ? pv.name().substring(pv.name().lastIndexOf('.') + 1) : pv.name();
        REnum.Variant var = ev.type().variants.get(short_);
        if (var == null) {
            throw RbisException.of("NameError", ev.type().name + " has no variant " + short_ + ".").error
                    .hint("Its variants are: " + String.join(", ", ev.type().variants.keySet())).raise();
        }
        if (ev.variant() != var) return false;
        if (pv.parts().size() != ev.values().size()) {
            throw RbisException.type(var.name() + " carries " + ev.values().size() + " value" + (ev.values().size() == 1 ? "" : "s")
                    + ", but the pattern has " + pv.parts().size() + ".");
        }
        for (int i = 0; i < pv.parts().size(); i++) if (!match(in, pv.parts().get(i), ev.values().get(i), env)) return false;
        return true;
    }

    private static Object resolve(String name, Env env) {
        String[] parts = name.split("\\.");
        Binding b = env.find(parts[0]);
        if (b == null) return null;
        Object cur = b.value;
        for (int i = 1; i < parts.length; i++) {
            if (cur instanceof REnum en) {
                REnum.Variant var = en.variants.get(parts[i]);
                if (var == null) return null;
                cur = var.fieldNames.isEmpty() ? var.unit : var;
            } else if (cur instanceof RModule m) {
                cur = m.members.get(parts[i]);
            } else {
                return null;
            }
        }
        return cur;
    }
}
