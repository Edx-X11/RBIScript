#!/usr/bin/env python3
"""Drives `rbis lsp` like an editor does and checks its answers. Used by CI: python3 tests/lsp/check_lsp.py <rbis command...>"""
import json, os, queue, subprocess, sys, threading

cmd = sys.argv[1:] or ['rbis']
p = subprocess.Popen(cmd + ['lsp'], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
q = queue.Queue()

def reader():
    while True:
        headers = {}
        while True:
            line = p.stdout.readline()
            if not line:
                return
            line = line.decode().strip()
            if not line:
                break
            k, v = line.split(':', 1)
            headers[k.lower()] = v.strip()
        q.put(json.loads(p.stdout.read(int(headers['content-length']))))

threading.Thread(target=reader, daemon=True).start()
diagnostics = []
next_id = [0]

def send(obj):
    b = json.dumps(obj).encode()
    p.stdin.write(b'Content-Length: %d\r\n\r\n' % len(b) + b)
    p.stdin.flush()

def request(method, params):
    next_id[0] += 1
    send({'jsonrpc': '2.0', 'id': next_id[0], 'method': method, 'params': params})
    while True:
        m = q.get(timeout=30)
        if m.get('id') == next_id[0]:
            return m.get('result')
        if m.get('method') == 'textDocument/publishDiagnostics':
            diagnostics.append(m['params']['diagnostics'])

def notify(method, params):
    send({'jsonrpc': '2.0', 'method': method, 'params': params})

failures = []
def check(name, ok):
    print(('ok   ' if ok else 'FAIL ') + name)
    if not ok:
        failures.append(name)

text = '''import rbi.rose

// Says hello in E_DX Rose pink.
fn greet(name: String, loud: Bool = false): String {
    return "Hello, {name}!"
}

enum Mood { Happy, Sleepy, Baa(level: Int) }

class Sheep {
    name: String
    init(n: String) { self.name = n }
    fn speak() => "Baa from {name}"
}

let notes = fs.read("notes.txt")
print(greet("Rbi"))
let names = select s.name from s in [Sheep("Rbi")] order by s.name
rule "quiet" when notes.len() == 0 { print("no notes") }
dialect Lights { on (room: Word) => room }
let lit = Lights #[on kitchen]
'''
uri = 'file:///tmp/demo.rbis'
lines = text.split('\n')
def at(needle, offset=0):
    for i, l in enumerate(lines):
        if needle in l:
            return {'textDocument': {'uri': uri}, 'position': {'line': i, 'character': l.index(needle) + offset}}

init = request('initialize', {'processId': None, 'rootUri': None, 'capabilities': {}})
check('initialize names the server', init['serverInfo']['name'] == 'rbis')
notify('initialized', {})
notify('textDocument/didOpen', {'textDocument': {'uri': uri, 'languageId': 'rbiscript', 'version': 1, 'text': text}})

def complete(line_text):
    t = text + line_text
    notify('textDocument/didChange', {'textDocument': {'uri': uri, 'version': 2}, 'contentChanges': [{'text': t}]})
    last = t.split('\n')
    return [x['label'] for x in request('textDocument/completion',
            {'textDocument': {'uri': uri}, 'position': {'line': len(last) - 1, 'character': len(last[-1])}})]

check('fs. completes the fs module', 'read' in complete('fs.') and 'watch' in complete('fs.'))
check('Mood. completes enum variants', complete('Mood.') == ['Happy', 'Sleepy', 'Baa'])
plain = complete('gre')
check('plain completion has the file, keywords and built-ins', all(x in plain for x in ['greet', 'Sheep', 'spawn', 'print', 'fs']))
check(': completes system events', 'headset_connected' in complete('events.on(:'))
notify('textDocument/didChange', {'textDocument': {'uri': uri, 'version': 3}, 'contentChanges': [{'text': text}]})

hover = request('textDocument/hover', at('greet("Rbi")', 2))['contents']['value']
check('hover shows the signature and doc comment', 'fn greet(name: String' in hover and 'Says hello' in hover)
fs_hover = request('textDocument/hover', at('fs.read', 4))['contents']['value']
check('hover on fs.read names the module', 'fs.read' in fs_hover and 'files and folders' in fs_hover)
loc = request('textDocument/definition', at('greet("Rbi")', 1))
check('definition jumps to the fn name', loc['range']['start'] == {'line': 3, 'character': 3})
symbols = request('textDocument/documentSymbol', {'textDocument': {'uri': uri}})
names = [s['name'] for s in symbols]
check('outline lists the declarations and rules', names == ['greet', 'Mood', 'Sheep', 'notes', 'names', 'quiet', 'Lights', 'lit'])
check('a rule shows as an event in the outline', [s['kind'] for s in symbols if s['name'] == 'quiet'] == [24])
q_hover = request('textDocument/hover', at('select', 1))['contents']['value']
check('hover on select explains queries', 'group by' in q_hover)
d_hover = request('textDocument/hover', at('dialect Lights', 1))['contents']['value']
check('hover on dialect explains phrases', 'Rebol' in d_hover)
sheep = [s for s in symbols if s['name'] == 'Sheep'][0]
check('outline nests members', sorted(c['name'] for c in sheep['children']) == ['init', 'name', 'speak'])
check('a field ends on its own line', [c for c in sheep['children'] if c['name'] == 'name'][0]['range']['end']['line'] == 10)

check('offers Format Document', init['capabilities'].get('documentFormattingProvider') is True)
messy = 'fn f() {\n\tif true {\nprint(1)   \n  }\n}\n'
notify('textDocument/didChange', {'textDocument': {'uri': uri, 'version': 4}, 'contentChanges': [{'text': messy}]})
edits = request('textDocument/formatting', {'textDocument': {'uri': uri}, 'options': {'tabSize': 4, 'insertSpaces': True}})
check('Format Document lays the file out', len(edits) == 1 and edits[0]['newText'] == 'fn f() {\n    if true {\n        print(1)\n    }\n}\n')
notify('textDocument/didChange', {'textDocument': {'uri': uri, 'version': 5}, 'contentChanges': [{'text': edits[0]['newText']}]})
check('a tidy file needs no edits', request('textDocument/formatting', {'textDocument': {'uri': uri}, 'options': {}}) == [])

notify('textDocument/didChange', {'textDocument': {'uri': uri, 'version': 6}, 'contentChanges': [{'text': text + 'let broken = (1 +\n'}]})
request('textDocument/hover', at('greet', 0))
check('a syntax error becomes a diagnostic', any(len(d) == 1 and 'Expected' in d[0]['message'] for d in diagnostics))
check('a clean file has no diagnostics', diagnostics and diagnostics[0] == [])

request('shutdown', None)
notify('exit', None)
check('exits cleanly', p.wait(timeout=15) == 0)
sys.exit(1 if failures else 0)
