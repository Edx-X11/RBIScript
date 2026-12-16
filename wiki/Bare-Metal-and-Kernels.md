# Bare Metal and Kernels

`rbis build` compiles RBIScript to machine code that runs with **no operating system underneath**: a kernel that a
PC boots into. The same code can also be built as a tiny Linux program, so you can try it without rebooting.

```text
power on
 └─► UEFI or BIOS firmware
      └─► Limine, the bootloader
           └─► your kernel, written in RBIScript
```

Limine handles the hard part of starting a PC: both kinds of firmware, switching the CPU into 64-bit mode, paging,
reading the disk and loading the kernel. Your kernel gets a running 64-bit CPU, a stack and a screen.

## Your first kernel

```rbis-bare
// hello.rbis
@entry
fn kmain() {
    set_color(0xF4A7C0)
    puts("Hello from my own kernel!\n")
    set_color(0xE8E0F0)
    puts("2 + 2 = ")
    put_int(2 + 2)
    puts("\n")
    halt()
}
```

Try it as a Linux program first. It's the same code, with text going to your terminal:

```sh
rbis build hello.rbis --target linux --run
```

Then build it as a kernel and boot it in a virtual machine:

```sh
curl -fL https://github.com/Limine-Bootloader/Limine/releases/latest/download/limine-binary.tar.gz | tar xz
make -C limine-binary
rbis build hello.rbis --iso --run            # BIOS
rbis build hello.rbis --iso --run --uefi     # UEFI firmware (OVMF)
```

`--iso` needs `xorriso`, and `--run` needs QEMU. On Arch that's `pacman -S libisoburn qemu-full edk2-ovmf`, and on
Debian or Ubuntu it's `apt install xorriso qemu-system-x86 ovmf`. Text goes to the serial port, which `--run` shows in
your terminal, and onto the screen.

The image is a hybrid ISO, so it also boots from a USB stick on a real PC (UEFI or legacy BIOS). Write it with your
usual tool, such as Ventoy, Fedora Media Writer or `dd`. `dd` overwrites the whole device you name, so check twice
that it's the stick.

A bigger example is [`examples/os/hello-kernel.rbis`](https://github.com/Edx-X11/RBIScript/blob/main/examples/os/hello-kernel.rbis).
It draws a gradient across the screen, prints the screen size, works out `fib(20)` and reads the CPU's maker with
`cpuid`.

## What you can use

With no operating system there's no memory manager, so kernel code uses the parts of RBIScript that map straight onto
the CPU:

| Works | Notes |
|---|---|
| Whole numbers | 64-bit. `+ - * / % **`, bit operators, comparisons, `and`/`or`, `? :`. `/` rounds toward zero and `%` takes the divisor's sign, as everywhere in RBIScript |
| `let`, `var`, `const` | in functions, and at the top for globals |
| `if`, `while`, `loop`, `for i in a..<b` | with `break`, `continue`, `return`, and `x() if cond` / `unless` |
| Functions | up to 6 parameters; recursion is fine |
| Pointers | `x as *mut u32`, `*p`, `p[i]`, `p + n` (counts items), `q - p` |
| Layouts | `p.field` through a pointer, including bit fields and array fields, and `Name.size` |
| Strings | `"text"` is a pointer to bytes ending in 0; `ord("A")` is 65 |
| `reserve(n)` | at the top: an `n`-byte buffer, zeroed when the kernel starts |
| `asm!("...")` | any x86-64 instruction, inline |

Floats, lists, tables, string interpolation (`"{x}"`), classes, closures and `try` need a runtime, so `rbis build`
refuses them with a message that says what to use instead. Imports are allowed, so the same file can sit in a
project, but modules like `fs` and `print` aren't there to call.

### Pointers and layouts

```rbis-bare
layout Entry packed {
    kind: u8 { present: 1, writable: 1, user: 1 }
    size: u32
    name: u8[8]
}

let table = reserve(256)

@entry
fn kmain() {
    let e = table as *mut Entry
    e.present = 1
    e.size = 4096
    memcpy(e.name, "kernel", 7)
    e[1].size = 8192                 // the next entry, Entry.size bytes on
    puts("first entry: ")
    puts(e.name)
    puts(", ")
    put_int(e.size + e[1].size)
    puts(" bytes\n")
}
```

Loads and stores use each field's own size: a `u8` field reads one byte, and an `i16` comes back sign-extended.

### The screen

On the Limine target, `framebuffer()` gives a pointer to Limine's framebuffer, or 0 when there isn't one. It's a
`Framebuffer` layout with `address`, `width`, `height`, `pitch` (bytes per row) and `bpp`, plus the colour masks.
Pixels are 32-bit `0xRRGGBB`:

```rbis-bare
@entry
fn kmain() {
    let fb = framebuffer()
    if fb == 0 { return 0 }
    for y in 0..<fb.height {
        let row = (fb.address + y * fb.pitch) as *mut u32
        for x in 0..<fb.width {
            row[x] = (x * 255 / fb.width) << 16 | (y * 255 / fb.height)
        }
    }
    puts("Pretty colours.\n")
    halt()
}
```

## The prelude

Every program gets these. They're written in RBIScript, in
[`prelude.rbis`](https://github.com/Edx-X11/RBIScript/blob/main/src/main/resources/bare/prelude.rbis), so you can read
how each one works:

| Function | What it does |
|---|---|
| `putc(c)`, `puts(s)` | writes a character or a string to the serial port and the screen (stdout on linux) |
| `put_int(n)`, `put_hex(n)` | writes a number in decimal or `0x` hex |
| `set_color(rgb)` | the colour of screen text |
| `fill_rect(fb, x, y, w, h, rgb)` | a filled rectangle, clipped to the screen |
| `draw_char(fb, c, x, y, rgb)` | one character from the built-in 5×7 font |
| `memset(p, value, n)`, `memcpy(dst, src, n)` | fill or copy bytes |
| `halt()` | stops the CPU for good (`cli; hlt` in a loop) |
| `serial_init()`, `serial_putc(c)` | COM1 at 38400 baud. `_start` calls `serial_init()` for you, and the wait for a free port has a timeout, so a PC with no serial port doesn't hang |

And these built-ins become single instructions:

| Built-in | Instruction |
|---|---|
| `outb(port, v)`, `outw`, `outl` | `out` (8, 16 and 32 bits) |
| `inb(port)`, `inw`, `inl` | `in` |
| `cli()`, `sti()`, `hlt()`, `pause()` | the same names |
| `framebuffer()`, `font_glyphs()` | Limine's framebuffer, and the font's bitmaps |
| `target_is_linux()` | 1 on the linux target, 0 on limine, so code can do both |

## Assembly in a kernel

In `rbis build`, `asm!` takes one string, and its lines go straight into the function where it's written. There are
no safety rules, because a kernel needs everything. That includes memory operands (`qword ptr [rax + 8]`), `push`
and `pop`, `call`, `in` and `out`, `lidt` and `lgdt`, `iretq` and `int`. Parameters and locals live on the stack at
`[rbp - 8]`, `[rbp - 16]` and so on, in the order they're declared, and a function returns its value in `rax`:

```rbis-bare
// Reads the CPU's timestamp counter: rdtsc leaves it split across edx and eax.
fn cycles() {
    asm!("rdtsc; shl rdx, 32; or rax, rdx; leave; ret")
    return 0
}

@entry
fn kmain() {
    let a = cycles()
    let b = cycles()
    puts(b > a ? "the clock ticks\n" : "time stands still\n")
}
```

`rbis build --asm` writes the whole program's assembly next to the output (`hello.elf.s`), so you can read exactly
what your code became. The code generator is kept simple so it's easy to follow. Every value passes through `rax`,
operands wait on the stack, and calls use the System V convention.

## Secure Boot

Secure Boot makes the firmware run only programs signed with a key it trusts. `rbis build --sign` sets up the whole
chain so that nothing in it can be swapped out:

1. The kernel is pinned in `limine.conf` by its BLAKE2b hash. Limine refuses a kernel that doesn't match.
2. The config's own hash is enrolled into Limine's EFI loader (`limine enroll-config`), so the config can't be edited.
3. That loader is signed with your key (`sbsign`), both on the disc and in the EFI boot image.

```sh
openssl req -newkey rsa:4096 -nodes -keyout db.key -new -x509 -sha256 -days 3650 -subj "/CN=My kernel/" -out db.crt
rbis build hello.rbis --sign db.key db.crt     # makes hello.iso; needs sbsigntool and mtools too
```

Then the firmware has to trust `db.crt`. Enrol it into the firmware's `db` with `sbctl`, KeyTool or your firmware's
setup screen. Or use shim and enrol it as a MOK with `mokutil --import`. Keep `db.key` private: anything signed
with it will boot on that machine.

Every built image pins the kernel's hash, signed or not. With Secure Boot on, Limine also insists on an enrolled
config and panics without one, so always use `--sign` for Secure Boot machines.

## How it's tested

CI checks all of this on every change:

- Every part of the subset is compiled for Linux, run, and checked against known output. A set of broken programs
  must fail with the expected messages.
- The machine code is byte-for-byte what GNU `as` and `ld` produce from the same assembly, for whole programs and
  the example kernel.
- The example kernel boots in QEMU through Limine on BIOS and on UEFI (OVMF), and CI reads its serial output.
- A signed image has a valid signature (`sbverify`) and still boots. A kernel swapped into it afterwards is refused.

## What's next

The kernel side grows one piece at a time: an interrupt table (IDT) with exception messages, the keyboard,
Limine's memory map and a page allocator, then timers. After that comes our own boot path, with `rbis build`
writing a UEFI program (a `.efi`) directly, so the firmware runs RBIScript with no bootloader in between. Limine stays
supported either way.

The Linux kernel's source is a good reference for how the hardware behaves. It's GPL-licensed, so read it to learn,
and write RBIScript's own version rather than copying it.
