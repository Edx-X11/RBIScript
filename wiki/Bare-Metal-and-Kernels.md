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
`cpuid`. The biggest is the [RBI Kernel](https://github.com/Edx-X11/RBI-OS-), RBI OS's kernel, with interrupts, a
timer, a UK keyboard, a memory manager and a shell, all in RBIScript.

## What you can use

With no operating system there's no memory manager, so kernel code uses the parts of RBIScript that map straight onto
the CPU:

| Works | Notes |
|---|---|
| Whole numbers and bools | 64-bit. `+ - * / % **`, bit operators, comparisons, `and`/`or`, `? :`, `??`. `/` rounds toward zero and `%` takes the divisor's sign, as everywhere in RBIScript. Comparisons give `true`/`false` |
| `let`, `var`, `const` | in functions, and at the top for globals |
| `if`, `while`, `loop`, `for` | `for i in a..<b` and `for x in TABLE`, with `break`, `continue`, `return`, and `x() if cond` / `unless` |
| `match` | on numbers, ranges, strings, enum values and constants, with `a \| b`, guards and names that catch the rest |
| Functions | up to 6 parameters, with defaults and named arguments; recursion is fine. A function with no return type gets one from what it returns |
| Structs | `struct` with `impl` methods and `self`, nested structs, global and local struct values |
| Enums | variants without data: `Mode.Idle` |
| Pointers | `x as *mut u32`, `*p`, `p[i]`, `p + n` (counts items), `q - p`, `addr(x)` |
| Layouts | `p.field` through a pointer, including bit fields and array fields, and `Name.size` |
| Strings | `"text"` is a pointer to bytes ending in 0; `ord("A")` is 65; `==` and `match` compare the text |
| `print(...)` and `"{x}"` | written straight out, no heap needed (see below) |
| Tables | `const MAP: list<u8> = [...]` or `list<string>`: constant data, read with `MAP[i]`, `MAP.len` |
| `reserve(n)` | at the top: an `n`-byte buffer, zeroed when the kernel starts. `reserve(Task.size * 64) as *mut Task` makes a table of structs |
| `import "file.rbis"` | pulls in another file's functions, structs and globals, each file once |
| `asm!("...")` | any x86-64 instruction, inline |
| `@interrupt` | one function that every interrupt and exception reaches (see below) |

Floats, growable lists and tables, classes, closures and `try` need a runtime, so `rbis build` refuses them with a
message that says what to use instead. Modules like `fs` aren't there to call.

### Structs, enums and match

Structs are reached by reference: a struct variable or parameter holds the struct's address, so a method that changes
`self.count` changes the caller's struct, and passing one around costs nothing.

```rbis-bare
enum Mode { Idle, Busy, Done }

struct Counter { count: u64, mode: Mode, limit: u32 }

impl Counter {
    fn bump(self, by = 1) {
        return 0 if self.mode == Mode.Done
        self.count += by
        self.mode = self.count >= self.limit ? Mode.Done : Mode.Busy
        return self.count
    }
}

var counter = Counter { count: 0, mode: Mode.Idle, limit: 5 }

fn mode_name(m) {
    return match m {
        Mode.Idle => "idle",
        Mode.Busy => "busy",
        _ => "done"
    }
}

@entry
fn kmain() {
    print(counter.bump(), counter.bump(by: 3), mode_name(counter.mode))   // 1 4 busy
    counter.bump(by: 10)
    print("now {counter.count}, {mode_name(counter.mode)}")              // now 14, done
}
```

### print and "{x}" strings

`print` works as it does everywhere in RBIScript: values with spaces between them and a new line after. Text prints
as text, `true` and `false` as words, and numbers in decimal. A `"{x}"` string inside `print` or `puts` is written out
piece by piece.

Used as a value instead (`log("Free: {n} MiB")`), a `"{x}"` string is built in a 256-byte buffer that belongs to that
line of code. It's filled in again each time the line runs, so keep the result only until that line runs again.
Longer text is cut off.

### Tables and imports

```rbis-bare
const SQUARES: list<u16> = [0, 1, 4, 9, 16, 25]
const NAMES: list<string> = ["zero", "one", "two"]

@entry
fn kmain() {
    var total = 0
    for s in SQUARES { total += s }
    print("sum of", SQUARES.len, "squares:", total, "and", NAMES[2])   // sum of 6 squares: 55 and two
}
```

`import "drivers/keyboard.rbis"` reads another file, relative to the one importing it, so a kernel can be split
into parts. The RBI Kernel imports one file per driver.

### Interrupts

Mark one function `@interrupt`. Every interrupt and CPU exception arrives there with an `InterruptFrame`: the
registers when it happened, `vector`, `error_code`, `rip`, `cs`, `rflags` and `rsp`. `rbis build` writes the 256
entry stubs that save the registers, call your function, put the registers back and return with `iretq`. The
prelude's `interrupts_init()` fills the interrupt table with them and loads it. Interrupts stay off until you call
`sti()`.

```rbis-bare
var breakpoints = 0

@interrupt
fn on_interrupt(frame: *InterruptFrame) {
    if frame.vector == 3 {             // int3: count it and carry on
        breakpoints += 1
        return 0
    }
    print("[PANIC] {exception_name(frame.vector)} at {frame.rip}, address {read_cr2()}")
    halt()
}

@entry
fn kmain() {
    interrupts_init()
    int3()
    print("breakpoints:", breakpoints)
    let nowhere = 16 as *mut u64
    print(*nowhere)                    // a page fault: on_interrupt reports it
}
```

Returning from the handler resumes where the interrupt happened. For a page fault that means trying the same
instruction again, so stop or fix the cause first. Hardware IRQs arrive here too once the PIC (or APIC) is set up;
the RBI Kernel's `pic.rbis` and `pit.rbis` show how.

### Memory

`memmap_count()` and `memmap_entry(i)` read Limine's memory map. Each entry has `base`, `length` and `kind`, where
0 is usable RAM. `hhdm_offset()` is where Limine maps all physical memory, so `phys + hhdm_offset()` reaches any
physical address. The RBI Kernel's `pmm.rbis` builds a page allocator from them.

### Files from the boot disk (modules)

A kernel can't read a disk until it has a driver for one, but Limine can: it loads extra files into memory next
to the kernel. `rbis build --iso --module FILE` puts a file on the image (give `--module` once per file), and the
kernel finds them with two built-ins:

```rbis-bare
@entry
fn kmain() {
    for i in 0..<module_count() {
        let m = module_entry(i)                 // a BootFile: address, size, path
        puts(m.path as *mut u8)                 // "/boot/FILE"
        print(":", m.size, "bytes")
    }
    halt()
}
```

`m.address` is where the file's bytes are; the memory is the kernel's to read for as long as it runs. Each module
is pinned in `limine.conf` by its BLAKE2b hash, like the kernel, so with `--sign` a module changed after signing
is refused. The RBI Kernel loads its programs this way, as one archive.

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
| `memmap_count()`, `memmap_entry(i)`, `hhdm_offset()` | Limine's memory map and its map of all physical memory |
| `module_count()`, `module_entry(i)` | the files Limine loaded for the kernel (`--module`) |
| `lidt(p)`, `lgdt(p)`, `invlpg(addr)` | load a descriptor table; drop one page from the TLB |
| `read_cr2()`, `read_cr3()`, `write_cr3(v)` | the faulting address; the page tables in use |
| `rdmsr(n)`, `wrmsr(n, v)` | model-specific registers, as 64-bit values |
| `cpuid(leaf, out)` | `eax`, `ebx`, `ecx`, `edx` into `out[0..3]` (`*mut u32`) |
| `int3()`, `isr_stubs()`, `addr(x)` | a breakpoint; where the interrupt stubs are; where a variable lives |
| `target_is_linux()` | 1 on the linux target, 0 on limine, so code can do both |

The prelude also has `str_eq` and `str_len`, `interrupts_init()` and `idt_set_gate(vector, handler, attributes)`,
and `exception_name(vector)`. Setting `text_hook = my_putc` sends all screen text to a function of your own, which
is how the RBI Kernel draws its console with its own font. A variable holding a function can be called like one.

## Assembly in a kernel

In `rbis build`, `asm!` takes one string, and its lines go straight into the function where it's written. There are
no safety rules, because a kernel needs everything. That includes memory operands (`qword ptr [rax + 8]`), `push`
and `pop`, `call`, `in` and `out`, `lidt` and `lgdt`, `iretq` and `int`, and what Ring 3 needs: `ltr ax`, `syscall`,
`sysretq` and `swapgs`. An instruction the assembler doesn't know can be given as its bytes: `.byte 0x0f, 0x0b`. Parameters and locals live on the stack at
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
