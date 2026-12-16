// RBIScript for VS Code: errors as you type, completion, hover, go-to-definition and an outline from the
// RBIScript language server (`rbis lsp`), plus run, check and test commands. No dependencies: the small
// language-server client below speaks the protocol itself.
const vscode = require('vscode');
const cp = require('child_process');

function terminal() {
  const existing = vscode.window.terminals.find(t => t.name === 'RBIScript');
  return existing || vscode.window.createTerminal({ name: 'RBIScript' });
}

function quote(p) {
  return process.platform === 'win32' ? `"${p}"` : `'${p.replace(/'/g, `'\\''`)}'`;
}

function settings() {
  return vscode.workspace.getConfiguration('rbiscript');
}

function rbis() {
  return settings().get('command') || 'rbis';
}

async function withFile(run) {
  const editor = vscode.window.activeTextEditor;
  if (!editor || editor.document.languageId !== 'rbiscript') {
    vscode.window.showWarningMessage('Open a .rbis file first.');
    return;
  }
  if (editor.document.isDirty) await editor.document.save();
  run(editor.document.uri.fsPath);
}

// ------------------------------------------------------------------------------------------- language server

class Client {
  constructor(output) {
    this.output = output;
    this.nextId = 1;
    this.pending = new Map();
    this.buffer = Buffer.alloc(0);
    this.diagnostics = vscode.languages.createDiagnosticCollection('rbiscript');
    this.proc = null;
    this.ready = null;
  }

  start() {
    const cmd = rbis();
    this.output.appendLine(`Starting ${cmd} lsp`);
    // rbis on Windows is rbis.cmd, which needs a shell to run
    this.proc = cp.spawn(cmd, ['lsp'], { shell: process.platform === 'win32', windowsHide: true });
    this.proc.stdout.on('data', chunk => this.receive(chunk));
    this.proc.stderr.on('data', chunk => this.output.append(chunk.toString()));
    this.proc.stdin.on('error', () => {}); // a server that never started can't be written to: 'error' below says why
    this.proc.on('error', err => { this.failed(err); this.gone(); });
    this.proc.on('exit', code => {
      this.output.appendLine(`rbis lsp stopped (exit code ${code})`);
      this.gone();
    });
    this.ready = this.request('initialize', { processId: process.pid, rootUri: null, capabilities: {} })
      .then(result => {
        this.notify('initialized', {});
        this.output.appendLine(`Connected to ${result.serverInfo.name} ${result.serverInfo.version}`);
        for (const doc of vscode.workspace.textDocuments) this.opened(doc);
      });
    this.ready.catch(() => {});
  }

  failed(err) {
    this.output.appendLine(`Couldn't start the language server: ${err.message}`);
    if (Client.warned) return;
    Client.warned = true;
    vscode.window.showInformationMessage(
      `RBIScript: couldn't run "${rbis()} lsp", so errors as you type and completion are off. ` +
      'Install rbis 0.3 or newer, or set rbiscript.command to its full path.', 'How to install')
      .then(choice => {
        if (choice) vscode.env.openExternal(vscode.Uri.parse('https://script.etworks.xyz/getting-started.html'));
      });
  }

  /** The server isn't running (it stopped, or never started): nothing waiting on it should wait any longer. */
  gone() {
    for (const { reject } of this.pending.values()) reject(new Error('The RBIScript language server stopped.'));
    this.pending.clear();
    this.proc = null;
  }

  stop() {
    if (!this.proc) return;
    const proc = this.proc;
    this.request('shutdown', null).finally(() => { this.notify('exit', null); setTimeout(() => proc.kill(), 1000); });
  }

  // JSON-RPC framing: Content-Length headers, then the JSON body
  receive(chunk) {
    this.buffer = Buffer.concat([this.buffer, chunk]);
    while (true) {
      const end = this.buffer.indexOf('\r\n\r\n');
      if (end < 0) return;
      const header = this.buffer.slice(0, end).toString('ascii');
      const match = /Content-Length:\s*(\d+)/i.exec(header);
      if (!match) { this.buffer = this.buffer.slice(end + 4); continue; }
      const length = Number(match[1]);
      if (this.buffer.length < end + 4 + length) return;
      const body = this.buffer.slice(end + 4, end + 4 + length).toString('utf8');
      this.buffer = this.buffer.slice(end + 4 + length);
      let msg;
      try { msg = JSON.parse(body); } catch { continue; }
      this.handle(msg);
    }
  }

  handle(msg) {
    if (msg.id !== undefined && this.pending.has(msg.id)) {
      const { resolve, reject } = this.pending.get(msg.id);
      this.pending.delete(msg.id);
      if (msg.error) reject(new Error(msg.error.message));
      else resolve(msg.result);
      return;
    }
    if (msg.method === 'textDocument/publishDiagnostics') {
      const uri = vscode.Uri.parse(msg.params.uri);
      this.diagnostics.set(uri, msg.params.diagnostics.map(d => {
        const diag = new vscode.Diagnostic(range(d.range), d.message,
          d.severity === 2 ? vscode.DiagnosticSeverity.Warning : vscode.DiagnosticSeverity.Error);
        diag.source = 'rbis';
        return diag;
      }));
    }
  }

  send(msg) {
    if (!this.proc || !this.proc.stdin.writable) return false;
    const body = Buffer.from(JSON.stringify({ jsonrpc: '2.0', ...msg }), 'utf8');
    this.proc.stdin.write(`Content-Length: ${body.length}\r\n\r\n`);
    this.proc.stdin.write(body);
    return true;
  }

  request(method, params) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      if (!this.send({ id, method, params })) {
        this.pending.delete(id);
        reject(new Error('The RBIScript language server isn\'t running.'));
      }
    });
  }

  notify(method, params) {
    this.send({ method, params });
  }

  opened(doc) {
    if (doc.languageId !== 'rbiscript') return;
    this.notify('textDocument/didOpen', {
      textDocument: { uri: doc.uri.toString(), languageId: 'rbiscript', version: doc.version, text: doc.getText() }
    });
  }

  changed(doc) {
    if (doc.languageId !== 'rbiscript') return;
    this.notify('textDocument/didChange', {
      textDocument: { uri: doc.uri.toString(), version: doc.version },
      contentChanges: [{ text: doc.getText() }]
    });
  }

  closed(doc) {
    if (doc.languageId !== 'rbiscript') return;
    this.notify('textDocument/didClose', { textDocument: { uri: doc.uri.toString() } });
    this.diagnostics.delete(doc.uri);
  }

  async at(method, doc, position) {
    if (!this.ready) return null;
    try {
      await this.ready;
      return await this.request(method, {
        textDocument: { uri: doc.uri.toString() },
        position: { line: position.line, character: position.character }
      });
    } catch {
      return null;
    }
  }
}

function range(r) {
  return new vscode.Range(r.start.line, r.start.character, r.end.line, r.end.character);
}

function markdown(contents) {
  if (!contents) return undefined;
  if (typeof contents === 'string') return new vscode.MarkdownString(contents);
  return new vscode.MarkdownString(contents.value || '');
}

// LSP numbers its kinds from 1; VS Code's enums start at 0
function symbol(s) {
  const d = new vscode.DocumentSymbol(s.name, s.detail || '', Math.max(0, (s.kind || 13) - 1), range(s.range), range(s.selectionRange));
  d.children = (s.children || []).map(symbol);
  return d;
}

let client = null; // the running language server (null when it's off)

function startServer(output) {
  if (!settings().get('languageServer', true)) return null;
  const c = new Client(output);
  c.start();
  return c;
}

function registerProviders(context) {
  const selector = { language: 'rbiscript' };
  context.subscriptions.push(
    vscode.workspace.onDidOpenTextDocument(doc => client && client.opened(doc)),
    vscode.workspace.onDidChangeTextDocument(e => client && client.changed(e.document)),
    vscode.workspace.onDidCloseTextDocument(doc => client && client.closed(doc)),
    vscode.languages.registerCompletionItemProvider(selector, {
      async provideCompletionItems(doc, position) {
        const items = client ? await client.at('textDocument/completion', doc, position) : null;
        return (items || []).map(i => {
          const item = new vscode.CompletionItem(i.label, Math.max(0, (i.kind || 1) - 1));
          item.detail = i.detail;
          item.documentation = markdown(i.documentation);
          return item;
        });
      }
    }, '.', ':'),
    vscode.languages.registerHoverProvider(selector, {
      async provideHover(doc, position) {
        const h = client ? await client.at('textDocument/hover', doc, position) : null;
        return h ? new vscode.Hover(markdown(h.contents)) : null;
      }
    }),
    vscode.languages.registerDefinitionProvider(selector, {
      async provideDefinition(doc, position) {
        const loc = client ? await client.at('textDocument/definition', doc, position) : null;
        return loc ? new vscode.Location(vscode.Uri.parse(loc.uri), range(loc.range)) : null;
      }
    }),
    vscode.languages.registerDocumentSymbolProvider(selector, {
      async provideDocumentSymbols(doc) {
        if (!client || !client.ready) return [];
        try {
          await client.ready;
          const symbols = await client.request('textDocument/documentSymbol', { textDocument: { uri: doc.uri.toString() } });
          return (symbols || []).map(symbol);
        } catch {
          return [];
        }
      }
    })
  );
}

function activate(context) {
  const send = text => { const t = terminal(); t.show(); t.sendText(text); };
  const output = vscode.window.createOutputChannel('RBIScript');
  registerProviders(context);
  client = startServer(output);
  context.subscriptions.push(
    output,
    vscode.commands.registerCommand('rbiscript.run', () => withFile(f => send(`${rbis()} ${quote(f)}`))),
    vscode.commands.registerCommand('rbiscript.check', () => withFile(f => send(`${rbis()} check ${quote(f)}`))),
    vscode.commands.registerCommand('rbiscript.test', () => send(`${rbis()} test`)),
    vscode.commands.registerCommand('rbiscript.repl', () => send(rbis())),
    vscode.commands.registerCommand('rbiscript.restartServer', () => {
      if (client) { client.stop(); client.diagnostics.dispose(); }
      Client.warned = false;
      client = startServer(output);
    }),
    vscode.workspace.onDidChangeConfiguration(e => {
      if (e.affectsConfiguration('rbiscript.languageServer') || e.affectsConfiguration('rbiscript.command')) {
        vscode.commands.executeCommand('rbiscript.restartServer');
      }
    }),
    { dispose: () => { if (client) { client.stop(); client.diagnostics.dispose(); } } }
  );
}

function deactivate() {}

module.exports = { activate, deactivate };
