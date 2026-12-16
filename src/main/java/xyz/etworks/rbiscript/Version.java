package xyz.etworks.rbiscript;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/** The version, filled in by the build (rbiscript.properties); "dev" for local builds. */
public final class Version {
    public static final String VERSION;

    static {
        String v = "dev";
        try (InputStream in = Version.class.getResourceAsStream("/rbiscript.properties")) {
            if (in != null) {
                Properties p = new Properties();
                p.load(in);
                String got = p.getProperty("version", "dev");
                if (!got.isBlank() && !got.contains("${")) v = got;
            }
        } catch (IOException ignored) {
            // keep "dev"
        }
        VERSION = v;
    }

    private Version() {
    }
}
