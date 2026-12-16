#!/usr/bin/env python3
"""
Builds the RBIScript website (GitHub Pages) into _site/.

  python3 site/build.py [--release release.json] [--tour tour.txt] [--window counter.png] [--out _site]

--release  GitHub's JSON for the latest release (optional; without it the page says the first release is coming)
--tour     the output of `rbis --no-color examples/tour.rbis` (optional; shown on the home page as real output)

The guide pages come from wiki/*.md, so the site and the wiki never disagree. ```rbis blocks are highlighted here
with the same colours as the VS Code extension. Needs Python 3.10+ and the `markdown` package.
"""
import argparse
import html
import json
import re
import shutil
from pathlib import Path

import markdown

ROOT = Path(__file__).resolve().parent.parent
REPO = "Edx-X11/RBIScript"
SITE_URL = "https://script.etworks.xyz/"
RELEASES = f"https://github.com/{REPO}/releases"

GUIDE = [  # (wiki file, page, nav title, description, group)
    ("Getting-Started.md", "getting-started.html", "Get started",
     "Install RBIScript on Linux, Windows or macOS, run your first .rbis script, use the prompt and set up your editor.", "Learn"),
    ("Tutorial.md", "tutorial.html", "Tutorial",
     "Build a complete tool step by step: values, functions, lists, shell commands, errors, files, classes, tests, services and sandboxing.", "Learn"),
    ("Coming-from-Other-Languages.md", "coming-from.html", "From other languages",
     "RBIScript side by side with Python, Bash, C#, Java and JavaScript: the same idea in each.", "Learn"),
    ("Cookbook.md", "cookbook.html", "Cookbook",
     "Short, complete RBIScript recipes: backups, Arch setup, graphics drivers, logs, web APIs, Discord, VRChat logs, services and more.", "Learn"),
    ("Language-Guide.md", "language.html", "Language",
     "The RBIScript language: types in two styles, functions, pipelines, structs, classes, enums and match, queries, dialects and native code.", "Reference"),
    ("Shell-and-System.md", "shell.html", "Shell & system",
     "Run commands safely, install packages, detect hardware, services, environments, capabilities and platforms.", "Reference"),
    ("Standard-Library.md", "library.html", "Library",
     "RBIScript's built-in functions and modules: strings, lists, json, http, time, math, terminal questions, ai, ui and more.", "Reference"),
    ("RBI-Modules.md", "rbi-modules.html", "RBI modules",
     "E_DX Rose colours, .rbicrate archives, EDX Live Weather and baafetch, built into RBIScript.", "Reference"),
    ("Behaviors-Views-and-States.md", "engines.html", "Behaviors & scripts",
     "Event-driven code: behaviors with ideas from Udon, Papyrus-style scripts, supervisors, views, states, grains and rules.", "Reference"),
    ("Errors-and-Testing.md", "testing.html", "Errors & tests",
     "Friendly errors, try/catch, ? and or fallbacks, defer, and rbis test with test, fuzz and bench blocks.", "Reference"),
    ("Bare-Metal-and-Kernels.md", "bare-metal.html", "Bare metal & kernels",
     "Write a kernel in RBIScript: rbis build, booting with Limine on UEFI and BIOS, pointers, the screen, asm! and Secure Boot.", "Reference"),
    ("CLI-Reference.md", "cli.html", "CLI reference",
     "Every rbis command and option: running, checking, testing, services, sandbox flags, environment variables and exit codes.", "Reference"),
    ("FAQ-and-Troubleshooting.md", "faq.html", "FAQ & help",
     "Answers to common RBIScript questions and fixes for common problems with installing, running and editors.", "Project"),
    ("Grammar-and-Internals.md", "internals.html", "Internals",
     "RBIScript's grammar rules and how the rbis interpreter is built in Java 21.", "Project"),
    ("Roadmap-and-Contributing.md", "roadmap.html", "Roadmap",
     "What works in RBIScript today, what's left, and how to contribute.", "Project"),
]
WIKI_LINKS = {Path(f).stem.replace("-", " "): page for f, page, _, _, _ in GUIDE}
WIKI_LINKS["Home"] = "index.html"

# ============================================================================================== highlighting

KEYWORDS = set("""if else unless match for in while loop break continue return try catch finally throw defer using
after spawn await expect on send rule when with""".split())
# select ... from ... where ...: only keywords when they aren't a method name (.where, .select)
QUERY = set("""select distinct from where group by into having order desc asc limit offset""".split())
DECL = set("""let var const fn class struct enum interface impl type behavior view state script supervisor service fuzz grain dialect platform app uses extern layout packed peg init body import as is
implements extends static pub priv readonly mut unsafe coroutine chan test bench new and or not timeout""".split())
TYPES = set("""Int Float String Bool List Map Table Any Void Symbol Path Fn Tuple Range Dec int float string str bool
list map table any void dec u8 u16 u32 u64 i8 i16 i32 i64 f32 f64""".split())
CONSTS = {"true", "false", "null"}
SELFS = {"self", "this", "super", "it", "wrapped"}

TOKEN = re.compile(r"""
  (?P<comment>//[^\n]*|/\*.*?\*/)
| (?P<shell>^[ \t]*\$[ \t][^\n]*)
| (?P<string>\$?p?"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*')
| (?P<cmd>`[^`\n]*`)
| (?P<deco>@[A-Za-z_]\w*)
| (?P<num>\b0x[0-9A-Fa-f_]+\b|\b\d[\d_]*(?:\.\d[\d_]*)?d?(?:<[A-Za-z_]\w*>)?)
| (?P<symbol>(?<![\w)\]]):[A-Za-z_]\w*)
| (?P<env>\$[A-Za-z_]\w*)
| (?P<word>[A-Za-z_]\w*!?)
| (?P<op>\|>|=>|->|<-|\?\?|\?\.|\.\.<?|==|!=|<=|>=|&&|\|\||[-+*/%=<>!&|^~?])
""", re.X | re.S | re.M)


def highlight(code: str) -> str:
    out = []
    pos = 0
    for m in TOKEN.finditer(code):
        out.append(html.escape(code[pos:m.start()]))
        kind = m.lastgroup
        text = m.group()
        cls = None
        if kind == "word":
            after = code[m.end():m.end() + 1]
            before = code[m.start() - 1:m.start()] if m.start() else ""
            if text in KEYWORDS or (text in QUERY and before != "." and after != "("):
                cls = "k"
            elif text in DECL:
                cls = "d"
            elif text in TYPES:
                cls = "t"
            elif text in CONSTS:
                cls = "c"
            elif text in SELFS:
                cls = "s"
            elif after == "(" or text.endswith("!"):
                cls = "f"
            elif text[0].isupper():
                cls = "t"
        else:
            cls = {"comment": "cm", "shell": "sh", "string": "str", "cmd": "sh", "deco": "dec", "num": "n",
                   "symbol": "sym", "env": "env", "op": "o"}[kind]
        if kind == "string":
            body = html.escape(text)
            body = re.sub(r"(\{[^{}]+\})", r'<span class="ip">\1</span>', body) if not text.startswith("'") else body
            out.append(f'<span class="str">{body}</span>')
        elif cls:
            out.append(f'<span class="{cls}">{html.escape(text)}</span>')
        else:
            out.append(html.escape(text))
        pos = m.end()
    out.append(html.escape(code[pos:]))
    return "".join(out)


def code_block(code: str, lang: str = "rbis") -> str:
    inner = highlight(code) if lang in ("rbis", "rbiscript", "") else html.escape(code)
    label = {"rbis": "rbis", "sh": "shell", "powershell": "PowerShell", "": "rbis", "text": "output"}.get(lang, lang)
    return f'<div class="code"><span class="code-lang">{html.escape(label)}</span><pre><code>{inner}</code></pre></div>'


FENCE = re.compile(r"^```([\w-]*)\n(.*?)^```\s*$", re.M | re.S)


def render_markdown(text: str) -> str:
    blocks = {}

    def stash(m):
        key = f"CODEBLOCK{len(blocks)}X"
        blocks[key] = code_block(m.group(2).rstrip("\n"), m.group(1).replace("-fragment", "").replace("-bare", ""))  # rbis-fragment: not checked; rbis-bare: built
        return f"\n{key}\n"

    text = FENCE.sub(stash, text)
    # GitHub wiki style: [[Link text|Page-Name]]
    text = re.sub(r"\[\[([^\]|]+)\|([^\]]+)\]\]",
                  lambda m: f"[{m.group(1)}]({WIKI_LINKS.get(m.group(2).replace('-', ' '), '#')})", text)
    text = re.sub(r"\[\[([^\]]+)\]\]", lambda m: f"[{m.group(1)}]({WIKI_LINKS.get(m.group(1), '#')})", text)
    body = markdown.markdown(text, extensions=["tables", "fenced_code", "sane_lists", "toc"],
                             extension_configs={"toc": {"permalink": False}})
    for key, value in blocks.items():
        body = body.replace(f"<p>{key}</p>", value).replace(key, value)
    # inline code in tables and text gets the mono font from CSS; external links open normally
    return body


# ============================================================================================== pages

def esc(s: str) -> str:
    return html.escape(s, quote=True)


def jsonld(rel: dict | None) -> str:
    data = {
        "@context": "https://schema.org", "@type": "SoftwareApplication", "@id": SITE_URL + "#app",
        "name": "RBIScript", "alternateName": ["rbis", "RBIScript language"],
        "description": "A free scripting language for installers, system tools and automation: Python's ease, C# and Java's "
                       "structure, safe shell commands, and .rbicrate, weather and E_DX Rose built in.",
        "url": SITE_URL, "applicationCategory": "DeveloperApplication", "operatingSystem": "Windows, macOS, Linux (Java 21)",
        "isAccessibleForFree": True, "offers": {"@type": "Offer", "price": "0", "priceCurrency": "GBP"},
        "license": "https://opensource.org/licenses/MIT", "downloadUrl": RELEASES,
        "author": {"@type": "Person", "@id": "https://maddie.etworks.xyz/#me", "name": "Maddie/Matta",
                   "alternateName": ["E_DX", "Edx-X11"], "url": "https://maddie.etworks.xyz/",
                   "sameAs": ["https://github.com/Edx-X11", "https://etworks.xyz/"]},
        "sameAs": [f"https://github.com/{REPO}"],
    }
    if rel and rel.get("tag_name"):
        data["softwareVersion"] = rel["tag_name"].lstrip("v")
    return '\n<script type="application/ld+json">' + json.dumps(data, ensure_ascii=False).replace("</", "<\\/") + "</script>"


def page(title: str, body: str, current: str, description: str, extra_head: str = "", robots: str = "index, follow") -> str:
    nav = [("index.html", "Home"), ("getting-started.html", "Get started"), ("tutorial.html", "Tutorial"),
           ("docs.html", "Docs"), ("cookbook.html", "Cookbook"), ("examples.html", "Examples"),
           (f"https://github.com/{REPO}", "GitHub")]
    links = "".join(f'<a href="{href}"{" aria-current=\"page\"" if href == current else ""}>{label}</a>' for href, label in nav)
    full_title = "RBIScript: the RBIndustries scripting language" if current == "index.html" else f"{title} · RBIScript"
    canonical = SITE_URL + ("" if current == "index.html" else current)
    return f"""<!doctype html>
<html lang="en-GB">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{esc(full_title)}</title>
<meta name="description" content="{esc(description)}">
<meta name="robots" content="{robots}">
<meta name="google-site-verification" content="t77h4sggH3XgYMzs8NRdiyl2HV5ctr5A-AEgLKgyeEc">
<meta name="theme-color" content="#160c12" media="(prefers-color-scheme: dark)">
<meta name="theme-color" content="#fbf4f5" media="(prefers-color-scheme: light)">
<script>try{{var t=localStorage.getItem('edx-theme');if(t==='light'||t==='dark')document.documentElement.dataset.theme=t}}catch(e){{}}</script>
<link rel="canonical" href="{canonical}">
<meta property="og:title" content="{esc(full_title)}">
<meta property="og:description" content="{esc(description)}">
<meta property="og:url" content="{canonical}">
<meta property="og:type" content="website">
<meta property="og:site_name" content="RBIScript">
<meta property="og:image" content="{SITE_URL}edx-logo.png">
<meta name="author" content="Maddie/Matta (E_DX)">{extra_head}
<link rel="icon" href="edx-logo.png">
<link rel="preload" href="fonts/SourceSans3.woff" as="font" type="font/woff" crossorigin>
<link rel="preload" href="fonts/AnonymousPro.woff" as="font" type="font/woff" crossorigin>
<link rel="stylesheet" href="edx-load.css">
<script src="edx-load.js"></script>
<link rel="stylesheet" href="rbis.css">
</head>
<body>
<div class="edx-load follow-scheme" aria-hidden="true"><img src="edx-logo.png" width="112" height="112" alt=""><p>RBIScript<span>script.etworks.xyz</span></p><b><i></i></b></div>
<a class="skip" href="#main">Skip to content</a>
<header class="top">
  <a class="brand" href="index.html"><span class="brand-mark">.rbis</span> RBIScript</a>
  <nav aria-label="Site">{links}</nav>
  <div class="search" role="search">
    <input type="search" id="q" placeholder="Search the docs  /" aria-label="Search the docs" autocomplete="off">
    <div class="results" id="results" hidden></div>
  </div>
  <button class="theme" type="button" aria-label="Switch between dark and light" title="Dark / light">◐</button>
</header>
<main id="main">
{body}
</main>
<footer class="foot">
  <p>RBIScript is MIT licensed · made by <a href="https://maddie.etworks.xyz/">Maddie/Matta (E_DX)</a> for RBIndustries ·
  part of <a href="https://etworks.xyz/">etworks.xyz</a></p>
  <p><a href="https://github.com/{REPO}">Source</a> · <a href="{RELEASES}">Releases</a> ·
  <a href="https://github.com/{REPO}/wiki">Wiki</a> · <a href="https://github.com/{REPO}/issues">Report a problem</a></p>
</footer>
<script src="rbis.js"></script>
</body>
</html>
"""


FEATURES = [
    ("Reads like Python", "Optional types, comprehensions, <code>for x in</code>, slices, <code>and</code>/<code>or</code>, "
     "and no semicolons."),
    ("Built like C# and Java", "Braces, classes with <code>{ get; set; }</code> properties, interfaces, "
     "<code>try/catch</code>, <code>?.</code> and <code>??</code>. Write <code>int x</code> or <code>let x: Int</code>."),
    ("Shell without the footguns", "<code>$ cmd</code> stops on failure, <code>{values}</code> are quoted for you, "
     "and <code>rbis --sandbox</code> runs a script you don't trust with only what you allow."),
    ("Installers, done properly", "<code>pkg.install</code> knows pacman and the AUR (and apt, dnf, winget...), "
     "<code>hw.gpu()</code> finds the card, and <code>expect</code> answers interactive prompts."),
    ("Errors that help", "Every error underlines the exact spot and suggests a fix. Handle them with "
     "<code>try</code>, <code>?</code> or <code>or { }</code>."),
    ("Concurrency built in", "<code>spawn</code>/<code>await</code>, Go channels, Lua coroutines, "
     "<code>after 5.sec =&gt;</code> and supervisors that restart failed tasks."),
    ("RBIndustries inside", "<code>.rbicrate</code> archives, EDX Live Weather, baafetch and E_DX Rose colours, "
     "ready to use."),
    ("Event-driven", "Ideas from Udon (events by name, <code>@synced</code> + <code>sync()</code>), Papyrus-style "
     "<code>script</code>s woken by timers and power or network events, and class states."),
    ("Grammars and little languages", "Janet-style <code>peg { }</code> grammars read like the text they match, and "
     "Rebol-style <code>dialect</code>s turn <code>net.rules #[allow 22 from lan]</code> into a firewall."),
    ("Small and tested", "One <code>rbis.jar</code>, no dependencies, Java 21. <code>rbis test</code>, "
     "<code>test</code> blocks and <code>fuzz</code> blocks that shrink what breaks them are built in."),
    ("Installs itself as a service", "A <code>service</code> block becomes a systemd unit (or a udev rule for a USB "
     "device), a Windows scheduled task or a macOS LaunchAgent with <code>rbis service install</code>."),
    ("Views in real windows", "SwiftUI-style <code>view</code>s open as E_DX Rose windows with <code>show()</code>, "
     "or draw to a PNG with <code>snapshot()</code>, no screen needed."),
    ("Queries and rules", "<code>select p.name from p in people where p.age &gt;= 18 order by p.age</code>, "
     "<code>group by</code> included. <code>rule \"low\" when hp &lt; 20 { }</code> runs as its condition turns true."),
    ("Values that last", "<code>@persist var</code> keeps a value between runs, Orleans-style <code>grain</code>s take "
     "one call at a time, and the opt-in <code>ai</code> module can call your <code>@tool</code> functions."),
]

HERO_CODE = '''#!/usr/bin/env rbis
import sys.pkg
import rbi.rose

fn install_all(list<string> pkgs, bool aur = false): int {
    var failed = 0
    for name in pkgs {
        print(rose.pink($"→ installing {name}"))
        pkg.install(name, aur: aur) or { failed += 1 }
    }
    return failed
}

if `lspci`.out.contains("NVIDIA") {
    $ sudo pacman -S --needed nvidia-open
}
let bad = install_all(["steam", "alcom-bin"], aur: true)
print(bad == 0 ? "All done ✿" : "{bad} need a look")'''

TASTES = [
    ("Two type styles, one language", '''let id = 101                     // can't change
var score: Int = 0               // can change, stays an Int
int lives = 3                    // C#/Java style
type HumanBPM = Int in 25..240   // 900 is a RangeError'''),
    ("Pipelines and placeholders", '''let avg = raw_heart_samples
    |> filter(_ < 100)
    |> drop_outliers(2)
    |> avg()
    |> round()'''),
    ("Enums and match", '''enum Net { Up(ip: String), Down, Failed(code: Int) }

match state {
    Up(ip)      => print("online at {ip}"),
    Failed(404) => print("not found"),
    _           => print("reconnecting")
}'''),
    ("Errors without the mess", '''fn read_config(String path) -> Config!IOError {
    return json.parse(fs.read(path)?)?
}
let cfg = read_config("app.json") or { Config.default() }'''),
    ("Interactive installers", '''expect $ sudo fdisk /dev/sdX {
    on "Command (m for help):" => send "g\\n"
    on "Command (m for help):" => send "w\\n"
}'''),
    ("Parsers that read like the text", '''let sensor = peg {
    bpm: capture(digits),
    space, "bpm", space,
    status: "[" + capture(word) + "]"
}
sensor.match("78 bpm [resting]").status   // "resting"'''),
    ("A service that installs itself", '''service NightlyBackup(start: at("02:30"), after: :network) {
    crate.pack(p"~/Documents", p"/mnt/backup/docs.rbicrate")
}
// rbis service install backup.rbis
// a systemd timer, a scheduled task or a LaunchAgent'''),
    ("A script that wakes on events", '''script BatteryWatcher {
    on init {
        self.register_event(:power_cable_unplugged)
    }
    on event(:power_cable_unplugged) {
        $ powerprofilesctl set power-saver
    }
}'''),
]


def home(rel: dict | None, tour: str | None, window: bool = False) -> str:
    if rel and rel.get("tag_name"):
        version = rel["tag_name"].lstrip("v")
        download = f'<a class="btn ghost" href="{RELEASES}/latest">Download {esc(version)}</a>'
        latest = f'<p class="small">Latest release: <a href="{esc(rel.get("html_url", RELEASES))}">{esc(version)}</a></p>'
    else:
        download = f'<a class="btn ghost" href="{RELEASES}">Releases</a>'
        latest = '<p class="small">The first release appears here as soon as it\'s built.</p>'
    features = "".join(f'<article class="card"><h3>{t}</h3><p>{d}</p></article>' for t, d in FEATURES)
    tastes = "".join(f'<figure class="taste"><figcaption>{esc(t)}</figcaption>{code_block(c)}</figure>' for t, c in TASTES)
    tour_html = ""
    if tour:
        tour_html = f"""
<section class="band" aria-labelledby="tour">
  <h2 id="tour">Real output</h2>
  <p class="lede">This is <code>examples/tour.rbis</code>, run by the build that made this page.</p>
  <div class="term"><div class="term-bar"><i></i><i></i><i></i><span>rbis examples/tour.rbis</span></div><pre>{esc(tour.strip())}</pre></div>
</section>"""
    if window:
        tour_html += """
<section class="band" aria-labelledby="window">
  <h2 id="window">A view, drawn</h2>
  <p class="lede">This is <code>examples/counter-window.rbis</code>, drawn by the build that made this page with
  <code>snapshot()</code>. With a screen, <code>show()</code> opens it as a window you can click.</p>
  <img class="shot" src="counter.png" width="460" alt="The sheep counter view: a title, a card showing 10 sheep with a progress bar, a night mode toggle and three buttons, in dark E_DX Rose colours.">
</section>"""
    return f"""
<section class="hero">
  <div class="hero-text">
    <p class="eyebrow">RBIndustries · .rbis</p>
    <h1>Scripts that read like Python and fail like they should.</h1>
    <p class="lede">RBIScript is a scripting language for installers, system tools and everyday automation.
    It has C# and Java's structure, runs shell commands as easily as bash, and has
    <code>.rbicrate</code>, EDX Live Weather, baafetch and E_DX Rose built in.</p>
    <div class="actions"><a class="btn" href="getting-started.html">Get started</a>{download}
    <a class="btn ghost" href="language.html">Read the guide</a></div>
    {latest}
  </div>
  <div class="hero-code">{code_block(HERO_CODE)}</div>
</section>

<section class="install" aria-labelledby="install">
  <h2 id="install">Install</h2>
  <div class="install-grid">
    <div><h3>Linux &amp; macOS</h3>{code_block("curl -fsSL https://script.etworks.xyz/install.sh | sh", "sh")}</div>
    <div><h3>Windows</h3>{code_block("irm https://script.etworks.xyz/install.ps1 | iex", "powershell")}</div>
  </div>
  <p class="small">Needs Java 21. Every download is checked against the release's SHA-256 sums.
  <a href="getting-started.html">More ways to install</a>.</p>
</section>

<section aria-labelledby="why">
  <h2 id="why">What it's like</h2>
  <div class="cards">{features}</div>
</section>

<section aria-labelledby="taste">
  <h2 id="taste">A taste</h2>
  <div class="tastes">{tastes}</div>
</section>
{tour_html}
<section class="band end" aria-labelledby="next">
  <h2 id="next">Where next</h2>
  <ul class="next">
    <li><a href="getting-started.html">Get started</a>: install it and run your first script</li>
    <li><a href="tutorial.html">The tutorial</a>: build a complete tool, one idea at a time</li>
    <li><a href="cookbook.html">The cookbook</a>: short, complete answers to common jobs</li>
    <li><a href="docs.html">All the docs</a>: the language, the library, the CLI and more</li>
    <li><a href="language.html">The language guide</a>: everything it does, with examples</li>
    <li><a href="shell.html">Shell &amp; system</a>: commands, packages, hardware and files</li>
    <li><a href="rbi-modules.html">RBI modules</a>: rose, crate, weather and baafetch</li>
    <li><a href="roadmap.html">Roadmap</a>: what works today and what's coming</li>
  </ul>
</section>
"""


def side_nav(current: str) -> str:
    out, group = [], None
    for _, p, t, _, g in GUIDE:
        if g != group:
            out.append(f'<p class="side-group">{g}</p>')
            group = g
        out.append(f'<a href="{p}"{" aria-current=\"page\"" if p == current else ""}>{t}</a>')
    out.append('<p class="side-group">More</p><a href="docs.html">All docs</a>'
               f'<a href="examples.html"{" aria-current=\"page\"" if current == "examples.html" else ""}>Examples</a>')
    return "".join(out)


def guide_page(md_file: str, page_name: str, title: str) -> str:
    text = (ROOT / "wiki" / md_file).read_text(encoding="utf-8")
    body = render_markdown(text)
    toc_items = re.findall(r'<h2 id="([^"]+)">(.*?)</h2>', body)
    toc = ""
    if len(toc_items) > 2:
        toc = '<nav class="toc" aria-label="On this page"><p>On this page</p>' + "".join(
            f'<a href="#{i}">{re.sub("<[^>]+>", "", t)}</a>' for i, t in toc_items) + "</nav>"
    pages = [(p, t) for _, p, t, _, _ in GUIDE]
    i = [p for p, _ in pages].index(page_name)
    prev_link = f'<a class="prev" href="{pages[i - 1][0]}"><span>Previous</span>{pages[i - 1][1]}</a>' if i > 0 else "<span></span>"
    next_link = f'<a class="next" href="{pages[i + 1][0]}"><span>Next</span>{pages[i + 1][1]}</a>' if i + 1 < len(pages) else ""
    edit = f'https://github.com/{REPO}/edit/main/wiki/{md_file}'
    return f"""<div class="doc-layout">
<aside class="side"><nav aria-label="Guide">{side_nav(page_name)}</nav></aside>
<article class="doc">{body}
<nav class="pager" aria-label="Pages">{prev_link}{next_link}</nav>
<p class="edit"><a href="{edit}">Suggest a change to this page</a> · the same page is in the <a href="https://github.com/{REPO}/wiki/{md_file[:-3]}">wiki</a></p>
</article>
{toc}
</div>"""


def docs_hub() -> str:
    groups = {}
    for _, p, t, d, g in GUIDE:
        groups.setdefault(g, []).append(f'<a class="doc-card" href="{p}"><h3>{esc(t)}</h3><p>{esc(d)}</p></a>')
    groups.setdefault("More", []).append('<a class="doc-card" href="examples.html"><h3>Examples</h3>'
                                         '<p>Complete example programs from the repository, with their source.</p></a>')
    intro = {"Learn": "Start here: install, then learn by building.",
             "Reference": "Everything in depth, to look things up.",
             "Project": "Help, how rbis works inside, and what's next.",
             "More": "Programs to read and run."}
    sections = "".join(f'<section><h2>{g}</h2><p class="small">{intro.get(g, "")}</p><div class="doc-cards">{"".join(c)}</div></section>'
                       for g, c in groups.items())
    return f"""<div class="doc-layout">
<aside class="side"><nav aria-label="Guide">{side_nav("docs.html")}</nav></aside>
<article class="doc wide"><h1>Documentation</h1>
<p class="lede">Everything about RBIScript, from your first script to native code. The same pages are in the
<a href="https://github.com/{REPO}/wiki">GitHub wiki</a>, and every code example on them is checked against the
language on every change. Press <kbd>/</kbd> to search.</p>
{sections}
</article>
<span></span>
</div>"""


def examples_page() -> str:
    items, nav = [], []
    for f in sorted((ROOT / "examples").glob("*.rbis")):
        code = f.read_text(encoding="utf-8")
        lines = code.split("\n")
        about = []
        for line in lines[1 if lines and lines[0].startswith("#!") else 0:]:
            if not line.startswith("//"):
                break
            about.append(line[2:].strip())
        title = f.stem.replace("-", " ").capitalize()
        anchor = f.stem
        nav.append(f'<a href="#{anchor}">{esc(title)}</a>')
        desc = esc(" ".join(a for a in about if a and not a.startswith("rbis ")))
        items.append(f'<section><h2 id="{anchor}">{esc(title)}</h2><p>{desc}</p>'
                     f'<p class="small"><code>rbis examples/{f.name}</code> · <a href="https://github.com/{REPO}/blob/main/examples/{f.name}">on GitHub</a></p>'
                     f'{code_block(code.rstrip(), "rbis")}</section>')
    return f"""<div class="doc-layout">
<aside class="side"><nav aria-label="Guide">{side_nav("examples.html")}</nav></aside>
<article class="doc"><h1>Examples</h1>
<p class="lede">Complete programs from the <a href="https://github.com/{REPO}/tree/main/examples">examples folder</a>.
CI runs the ones that need no network or hardware on every change, so they always work with the current rbis.</p>
{"".join(items)}
</article>
<nav class="toc" aria-label="On this page"><p>Examples</p>{"".join(nav)}</nav>
</div>"""


def search_index() -> list:
    """Every section of every guide page: its page, anchor, heading and plain text, for the search box."""
    out = []
    for md_file, page_name, title, _, _ in GUIDE:
        body = render_markdown((ROOT / "wiki" / md_file).read_text(encoding="utf-8"))
        parts = re.split(r'(<h[23] id="[^"]+">.*?</h[23]>)', body)
        anchor, heading = "", title
        for part in parts:
            m = re.match(r'<h[23] id="([^"]+)">(.*?)</h[23]>', part)
            if m:
                anchor, heading = m.group(1), html.unescape(re.sub("<[^>]+>", "", m.group(2)))
                continue
            text = html.unescape(re.sub(r"\s+", " ", re.sub("<[^>]+>", " ", part))).strip()
            if text or anchor:
                out.append({"p": page_name, "a": anchor, "t": title, "h": heading, "x": text[:1500]})
    for f in sorted((ROOT / "examples").glob("*.rbis")):
        out.append({"p": "examples.html", "a": f.stem, "t": "Examples", "h": f.stem.replace("-", " "),
                    "x": f.read_text(encoding="utf-8")[:1500]})
    return out


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--release")
    ap.add_argument("--tour")
    ap.add_argument("--window", help="a PNG of examples/counter-window.rbis (rbis examples/counter-window.rbis --picture)")
    ap.add_argument("--out", default="_site")
    args = ap.parse_args()
    rel = None
    if args.release:
        try:
            rel = json.loads(Path(args.release).read_text(encoding="utf-8"))
        except (OSError, ValueError):
            rel = None
    tour = Path(args.tour).read_text(encoding="utf-8") if args.tour and Path(args.tour).exists() else None

    out = Path(args.out)
    if out.exists():
        shutil.rmtree(out)
    shutil.copytree(ROOT / "site" / "static", out)
    for f in ("install.sh", "install.ps1"):
        shutil.copy(ROOT / "dist" / f, out / f)
    (out / "CNAME").write_text("script.etworks.xyz\n", encoding="utf-8")
    (out / ".nojekyll").write_text("", encoding="utf-8")

    window = bool(args.window and Path(args.window).exists())
    if window:
        shutil.copy(args.window, out / "counter.png")
    (out / "index.html").write_text(page("Home", home(rel, tour, window), "index.html",
        "RBIScript is a free scripting language for installers, system tools and automation: Python's ease, C# and Java's "
        "structure, safe shell commands, and .rbicrate, weather and E_DX Rose built in.", jsonld(rel)), encoding="utf-8")
    for md_file, page_name, title, desc, _ in GUIDE:
        (out / page_name).write_text(page(title, guide_page(md_file, page_name, title), page_name, desc), encoding="utf-8")
    (out / "docs.html").write_text(page("Documentation", docs_hub(), "docs.html",
        "All RBIScript documentation: getting started, a full tutorial, a cookbook, the language and library reference, the CLI and FAQ."),
        encoding="utf-8")
    (out / "examples.html").write_text(page("Examples", examples_page(), "examples.html",
        "Complete RBIScript example programs: installers, a firewall, native code, a platform app, windows, logs and more."),
        encoding="utf-8")
    (out / "search.json").write_text(json.dumps(search_index(), ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    (out / "404.html").write_text(page("Not found", """<section class="hero small-hero"><div class="hero-text">
<h1>Nothing here.</h1><p class="lede">That page doesn't exist (or moved). <a href="index.html">Back home</a>.</p></div></section>""",
        "404.html", "Page not found.", robots="noindex"), encoding="utf-8")
    pages = ["", *[p for _, p, _, _, _ in GUIDE], "docs.html", "examples.html"]
    (out / "sitemap.xml").write_text('<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n'
        + "".join(f"  <url><loc>{SITE_URL}{p}</loc></url>\n" for p in pages) + "</urlset>\n", encoding="utf-8")
    (out / "robots.txt").write_text(f"User-agent: *\nAllow: /\nSitemap: {SITE_URL}sitemap.xml\n", encoding="utf-8")
    print(f"Built {len(pages)} pages into {out}/")


if __name__ == "__main__":
    main()
