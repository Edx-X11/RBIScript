# Publishing to stores

Every release (each merge to `main`) builds `rbis.jar`, the installers, the VS Code extension (`.vsix`) and an
Arch `PKGBUILD`, and puts them on the [releases page](https://github.com/Edx-X11/RBIScript/releases). It can also
publish to three stores. Each store needs a secret, set once in the repository under **Settings → Secrets and
variables → Actions → New repository secret**. Until a secret is set, that store is skipped (the release log
says so), and a store being down never stops a release.

| Store | Secret | What it gives people |
| --- | --- | --- |
| [Open VSX](https://open-vsx.org/) | `OVSX_TOKEN` | The extension in VSCodium, Cursor, Gitpod and other VS Code builds |
| [VS Code Marketplace](https://marketplace.visualstudio.com/) | `VSCE_PAT` | The extension in Microsoft's VS Code, by searching *RBIScript* |
| [AUR](https://aur.archlinux.org/) | `AUR_SSH_KEY` | `yay -S rbiscript-bin` on Arch |

## Open VSX (`OVSX_TOKEN`)

1. Sign in at [open-vsx.org](https://open-vsx.org/) with GitHub (Edx-X11).
2. Sign the Eclipse publisher agreement when it asks (open-vsx.org → your avatar → *Settings*).
3. *Settings → Access Tokens → Generate New Token*, named `RBIScript releases`. Copy it.
4. Add it as the `OVSX_TOKEN` secret. The next release creates the `edx-x11` namespace and publishes.

## VS Code Marketplace (`VSCE_PAT`)

1. Sign in at [dev.azure.com](https://dev.azure.com/) with a Microsoft account and create an organisation if it asks.
2. *User settings → Personal access tokens → New Token*: organisation **All accessible organizations**, scope
   **Marketplace → Manage**. Copy it.
3. At [marketplace.visualstudio.com/manage](https://marketplace.visualstudio.com/manage), create a publisher with the
   ID **`edx-x11`** (it has to match `publisher` in `editors/vscode/package.json`), name *E_DX*.
4. Add the token as the `VSCE_PAT` secret.

## AUR (`AUR_SSH_KEY`)

The AUR takes packages over SSH, so the release needs a key of its own (don't reuse your personal one).

1. Make a key pair (in PowerShell or Git Bash; press Enter for no passphrase):
   `ssh-keygen -t ed25519 -C "RBIScript releases" -f aur_rbiscript`
2. Sign in at [aur.archlinux.org](https://aur.archlinux.org/) (make an account if needed), open *My Account* and
   paste the contents of **`aur_rbiscript.pub`** into *SSH Public Key*. Save.
3. Add the contents of **`aur_rbiscript`** (the private key, no `.pub`) as the `AUR_SSH_KEY` secret, then delete both
   files from your computer.
4. The next release creates `rbiscript-bin` on the AUR and updates it on every release after.

The `PKGBUILD` comes from `packaging/aur/PKGBUILD.in`, and `packaging/aur/srcinfo.sh` writes the `.SRCINFO` the AUR
needs (what `makepkg --printsrcinfo` would print, without needing Arch). Both the jar and the licence are checked
against their SHA-256.

## Trying a release again

To publish again without a new merge: **Actions → Release → Run workflow**. Each run makes a new version number.
