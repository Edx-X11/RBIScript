package xyz.etworks.rbiscript.runtime;

/** What a backtick command gives back: its output, its error output and its exit code. */
public record ShellResult(String command, String out, String err, int code) {
    public boolean ok() {
        return code == 0;
    }
}
