// RBIScript for VS Code: run, check and test .rbis files in a terminal. No dependencies.
const vscode = require('vscode');

function terminal() {
  const existing = vscode.window.terminals.find(t => t.name === 'RBIScript');
  return existing || vscode.window.createTerminal({ name: 'RBIScript' });
}

function quote(p) {
  return process.platform === 'win32' ? `"${p}"` : `'${p.replace(/'/g, `'\\''`)}'`;
}

function rbis() {
  return vscode.workspace.getConfiguration('rbiscript').get('command') || 'rbis';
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

function activate(context) {
  const send = text => { const t = terminal(); t.show(); t.sendText(text); };
  context.subscriptions.push(
    vscode.commands.registerCommand('rbiscript.run', () => withFile(f => send(`${rbis()} ${quote(f)}`))),
    vscode.commands.registerCommand('rbiscript.check', () => withFile(f => send(`${rbis()} check ${quote(f)}`))),
    vscode.commands.registerCommand('rbiscript.test', () => send(`${rbis()} test`)),
    vscode.commands.registerCommand('rbiscript.repl', () => send(rbis()))
  );
}

function deactivate() {}

module.exports = { activate, deactivate };
