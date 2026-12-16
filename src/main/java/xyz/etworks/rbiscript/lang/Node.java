package xyz.etworks.rbiscript.lang;

import java.util.List;

/** The syntax tree. Every node carries where it starts so errors can point at it. */
public sealed interface Node {

    Pos pos();

    record Pos(int line, int col) {
    }

    // ============================================================================================== pieces

    /** A call argument: {@code name: value} or just {@code value}. */
    record Arg(String name, Node value, boolean spread) {
    }

    /** A parameter: {@code mut name: Type = default}. */
    record Param(String name, TypeRef type, Node def, boolean mutable, boolean rest) {
    }

    record Decorator(String name, List<Arg> args) {
    }

    /** Table entry: {@code key: value}, {@code "key": value}, {@code [expr]: value} or just {@code value}. */
    record Entry(String key, Node keyExpr, Node value) {
    }

    record MatchArm(Pattern pattern, Node guard, Node body) {
    }

    record Catch(TypeRef type, String name, Block body) {
    }

    // ============================================================================================== patterns

    sealed interface Pattern {
    }

    record PWild() implements Pattern {
    }

    record PLit(Object value) implements Pattern {
    }

    record PRange(Object from, Object to, boolean inclusive) implements Pattern {
    }

    /** A bare name: binds the value, unless it names an enum variant or a type in scope. */
    record PName(String name) implements Pattern {
    }

    record PVariant(String name, List<Pattern> parts) implements Pattern {
    }

    record PList(List<Pattern> items, String rest) implements Pattern {
    }

    record POr(List<Pattern> options) implements Pattern {
    }

    record PType(TypeRef type, String bind) implements Pattern {
    }

    // ============================================================================================== expressions

    record Lit(Pos pos, Object value) implements Node {
    }

    /** A string with {@code {expr}} pieces: each part is a String or a Node. */
    record Interp(Pos pos, List<Object> parts) implements Node {
    }

    record PathLit(Pos pos, Node text) implements Node {
    }

    record Ident(Pos pos, String name) implements Node {
    }

    record EnvVar(Pos pos, String name) implements Node {
    }

    record SelfRef(Pos pos) implements Node {
    }

    record SuperRef(Pos pos) implements Node {
    }

    record ListLit(Pos pos, List<Node> items) implements Node {
    }

    record TupleLit(Pos pos, List<Node> items) implements Node {
    }

    record Comprehension(Pos pos, Node expr, List<String> vars, Node iter, Node cond) implements Node {
    }

    /**
     * {@code select p.name, p.age from p in people where p.age >= 18 order by p.age desc limit 3}: a query over
     * anything that can be looped over. One unnamed column gives a list of values; several (or named ones) give a
     * list of tables. {@code group by key into g} turns the rows into groups ({@code g.key}, {@code g.items},
     * {@code g.count}) that {@code having}, {@code order by} and the columns then see.
     */
    record Query(Pos pos, boolean distinct, List<Column> columns, List<String> vars, Node source, Node where,
                 Node groupBy, String into, Node having, List<OrderKey> orderBy, Node limit, Node offset) implements Node {
    }

    /** One column of a select: {@code name: expr}, or just {@code expr} (named after its last field). */
    record Column(String name, Node expr, boolean named) {
    }

    record OrderKey(Node key, boolean descending) {
    }

    /**
     * {@code #[allow 22 from lan]}: a quoted block (from Rebol). Bare words stay words (symbols), {@code (expr)} is
     * worked out, {@code {...}} is code to run later, nested {@code [...]} are blocks. {@code lines} holds each item's
     * line, so a dialect can treat each line as one sentence.
     */
    record QuotedBlock(Pos pos, List<Node> items, List<Integer> lines, List<Integer> cols) implements Node {
    }

    /** {@code with caps(read: [...]) { ... }}: runs the block with the value's limits (capabilities, for now). */
    record With(Pos pos, Node value, Block body) implements Node {
    }

    /**
     * {@code platform Cli(read: [...], run: [...]) { fn say(text) { ... } }}: the effects an app may use (from Roc).
     * Its settings limit the platform itself; its functions are all an app gets.
     */
    record Platform(Pos pos, String name, List<Arg> args, Block body) implements Node {
    }

    /** {@code app "name" uses Cli, Files { ... }}: runs with no access of its own, only its platforms' functions. */
    record App(Pos pos, String name, List<Node> platforms, Block body) implements Node {
    }

    /** {@code extern "c" fn getpid(): i32}: a C function from a library ("c" is the C library). */
    record Extern(Pos pos, String lib, String name, List<Param> params, TypeRef ret) implements Node {
    }

    /**
     * {@code layout Header packed { magic: u32, flags: u8 { ready: 1, mode: 3 }, name: u8[16] }}: how bytes are laid
     * out in native memory, C-style (aligned unless packed). Bit fields name ranges inside a field, lowest bit first.
     */
    record Layout(Pos pos, String name, boolean packed, List<LayoutField> fields) implements Node {
    }

    record LayoutField(String name, String type, int count, List<BitField> bits) {
    }

    record BitField(String name, int width) {
    }

    /** {@code assert x == 3} (or {@code assert(x, "message")}): on failure it shows the code and, for a comparison, both sides. */
    record Assert(Pos pos, Node cond, Node message, String source) implements Node {
    }

    /** A bare word inside a quoted block. */
    record WordLit(Pos pos, String name) implements Node {
    }

    /**
     * {@code dialect Firewall { var rules = []; allow (port: Int) from (zone: Word) => ...; on end => rules }}: a
     * little language for quoted blocks. Each phrase is a pattern of words and typed slots with code to run.
     */
    record Dialect(Pos pos, String name, List<Node> members, List<Phrase> phrases, Node onStart, Node onEnd) implements Node {
    }

    /** One phrase of a dialect: {@code allow (port: Int) from? (zone: Word)} {@code => body}. */
    record Phrase(Pos pos, List<PhrasePart> parts, Node body) {
    }

    /** A literal word to match ({@code word != null}), or a slot that binds a value of a type. */
    record PhrasePart(String word, String slot, TypeRef type, boolean optional, boolean many) {
    }

    /** {@code pre(x)} or {@code pre(x, otherwise)}: the value x had before its latest change (Lucid's pre). */
    record Pre(Pos pos, String name, Node otherwise) implements Node {
    }

    /**
     * {@code rule "low health" when player.hp < 20 { ... }}: runs its block each time the condition turns true.
     * It's checked whenever something it reads changes ({@code reads}: the names and fields in the condition).
     */
    record Rule(Pos pos, String name, Node when, Block body, java.util.Set<String> reads) implements Node {
    }

    /** {@code {key: value for k, v in table if cond}}. */
    record TableComprehension(Pos pos, Node key, Node value, List<String> vars, Node iter, Node cond) implements Node {
    }

    record TableLit(Pos pos, List<Entry> entries) implements Node {
    }

    record Unary(Pos pos, String op, Node e) implements Node {
    }

    record Binary(Pos pos, String op, Node l, Node r) implements Node {
    }

    /** {@code a or { fallback }}: the fallback runs when {@code a} throws, or gives false, null or an error. */
    record OrElse(Pos pos, Node l, Node fallback) implements Node {
    }

    record Ternary(Pos pos, Node cond, Node yes, Node no) implements Node {
    }

    record Assign(Pos pos, Node target, String op, Node value) implements Node {
    }

    record Send(Pos pos, Node channel, Node value) implements Node {
    }

    record Call(Pos pos, Node callee, List<Arg> args, Node block) implements Node {
    }

    record Member(Pos pos, Node obj, String name, boolean safe) implements Node {
    }

    record Index(Pos pos, Node obj, Node index, boolean safe) implements Node {
    }

    record Slice(Pos pos, Node obj, Node from, Node to, Node step) implements Node {
    }

    /** {@code a < b <= c}: each middle value is worked out once. */
    record CompareChain(Pos pos, List<Node> operands, List<String> ops) implements Node {
    }

    record Propagate(Pos pos, Node e) implements Node {
    }

    record Lambda(Pos pos, String name, List<Param> params, TypeRef ret, Node body) implements Node {
    }

    record Backtick(Pos pos, List<Object> parts) implements Node {
    }

    record Match(Pos pos, Node subject, List<MatchArm> arms) implements Node {
    }

    record After(Pos pos, Node delay, Node action) implements Node {
    }

    record Spawn(Pos pos, Node body) implements Node {
    }

    record Await(Pos pos, Node e) implements Node {
    }

    record CoroutineLit(Pos pos, Block body) implements Node {
    }

    record Cast(Pos pos, Node e, TypeRef type) implements Node {
    }

    record Is(Pos pos, Node e, TypeRef type, boolean negate) implements Node {
    }

    record RangeE(Pos pos, Node from, Node to, boolean inclusive) implements Node {
    }

    record StructLit(Pos pos, String name, List<Arg> fields) implements Node {
    }

    record ChanNew(Pos pos, TypeRef elem, List<Arg> args) implements Node {
    }

    record Deref(Pos pos, Node e) implements Node {
    }

    // ============================================================================================== statements

    record Block(Pos pos, List<Node> stmts) implements Node {
    }

    record ExprStmt(Pos pos, Node e) implements Node {
    }

    /** {@code stmt if cond} / {@code stmt unless cond}. */
    record CondStmt(Pos pos, Node stmt, Node cond, boolean unless) implements Node {
    }

    /** let / var / const. {@code names} has several entries for {@code let [a, b] = ...} or {@code let (a, b) = ...}. */
    record VarDecl(Pos pos, String kind, String name, List<String> names, TypeRef type, Node init,
                   String hookParam, Block hook, List<Decorator> decorators, String vis, boolean readonly)
            implements Node {
    }

    record FnDecl(Pos pos, String name, List<String> generics, List<Param> params, TypeRef ret, Node body,
                  List<Decorator> decorators, String vis, boolean isStatic, boolean hasSelf) implements Node {
    }

    /** class, struct, behavior and view: one shape. */
    record ClassDecl(Pos pos, String kind, String name, List<String> generics, List<TypeRef> supers,
                     List<VarDecl> fields, List<FnDecl> methods, FnDecl init, List<FnDecl> events, Block body,
                     List<Decorator> decorators, List<ClassDecl> states) implements Node {
    }

    /** {@code peg { name: capture(digits), space, "bpm" }}: a parsing-expression grammar, Janet-style. */
    record PegLit(Pos pos, List<Entry> parts) implements Node {
    }

    /** Erlang-style {@code supervisor Name(strategy: :one_for_one, max_restarts: 5) { spawn worker() }}. */
    record Supervisor(Pos pos, String name, List<Arg> args, List<Node> children) implements Node {
    }

    /**
     * {@code service Name(start: :login, restart: :on_failure) { ... }}: code that runs in the background as a
     * service. {@code rbis service install file.rbis} turns it into a systemd unit (and udev rule), a Windows
     * scheduled task or a macOS LaunchAgent.
     */
    record Service(Pos pos, String name, List<Arg> args, Block body) implements Node {
    }

    /** {@code x |> f(args)}: f(x, args), or x.f(args) when f isn't a function in scope. */
    record Pipe(Pos pos, Node value, Node target) implements Node {
    }

    /** One step of an expect block: wait for {@code pattern} in the output, then send text or run code. */
    record ExpectRule(Node pattern, Node send, Node action) {
    }

    /** Tcl-style {@code expect $ cmd { on "prompt" => send "answer\n" }}. */
    record Expect(Pos pos, List<Object> command, Node commandExpr, List<ExpectRule> rules, Node timeout) implements Node {
    }

    record InterfaceDecl(Pos pos, String name, List<VarDecl> fields, List<FnDecl> methods) implements Node {
    }

    record ImplDecl(Pos pos, String name, List<TypeRef> supers, List<FnDecl> methods) implements Node {
    }

    record EnumVariant(String name, List<String> fieldNames, List<TypeRef> types) {
    }

    record EnumDecl(Pos pos, String name, List<EnumVariant> variants, List<FnDecl> methods) implements Node {
    }

    record TypeAlias(Pos pos, String name, TypeRef type) implements Node {
    }

    record Import(Pos pos, String path, String alias, boolean file) implements Node {
    }

    record If(Pos pos, Node cond, Block then, Node otherwise) implements Node {
    }

    record While(Pos pos, Node cond, Block body) implements Node {
    }

    record Loop(Pos pos, Block body) implements Node {
    }

    record For(Pos pos, List<String> vars, Node iter, Block body) implements Node {
    }

    record Try(Pos pos, Block body, List<Catch> catches, Block fin) implements Node {
    }

    record Return(Pos pos, Node value) implements Node {
    }

    record Break(Pos pos) implements Node {
    }

    record Continue(Pos pos) implements Node {
    }

    record Throw(Pos pos, Node value) implements Node {
    }

    record Defer(Pos pos, Node body) implements Node {
    }

    record Unsafe(Pos pos, Block body) implements Node {
    }

    record Using(Pos pos, String name, Node value, Block body) implements Node {
    }

    record ShellLine(Pos pos, List<Object> parts, String source) implements Node {
    }
}
