#!/bin/sh
# Rebuilds a program made by rbis build --asm with GNU as + ld, and checks the code is the same byte for byte.
# usage: same-as-gnu.sh PROGRAM BASE   (PROGRAM.s must be next to it)
set -e
p=$1; base=$2
python3 - "$p" <<'PY'
import re,sys
p=sys.argv[1]
regs=set('rax rbx rcx rdx rsi rdi rsp rbp r8 r9 r10 r11 r12 r13 r14 r15 eax ebx ecx edx esi edi esp ebp'.split()+[f'r{i}d' for i in range(8,16)]+['cr0','cr2','cr3','cr4','cr8'])
out=[]
for l in open(p+'.s'):
    m=re.match(r'^    mov (r[a-z0-9]+), ([A-Za-z_.][A-Za-z0-9_.]*)$',l.rstrip('\n'))
    if m and m.group(2) not in regs: l=f'    movabs {m.group(1)}, offset {m.group(2)}\n'
    out.append(l)
open(p+'.gnu.s','w').write(''.join(out))
PY
as -o $p.o $p.gnu.s
ld -nostdlib -static -Ttext=$base -e _start -o $p.gnu $p.o 2>/dev/null
objcopy -O binary -j .text $p.gnu $p.gnu.bin
python3 - "$p" <<'PY'
import sys,struct
p=sys.argv[1]
d=open(p,'rb').read()
ph=struct.unpack_from('<IIQQQQQQ',d,64)
mine=d[ph[2]:ph[2]+ph[5]]
ref=open(p+'.gnu.bin','rb').read()
if mine==ref: print(f"rbis build: all {len(mine)} bytes of {p.split(chr(47))[-1]} match GNU as.")
else:
    n=min(len(mine),len(ref)); i=next((k for k in range(n) if mine[k]!=ref[k]),n)
    print(f"{p}: differ at {hex(i)} (mine {len(mine)}, as {len(ref)})", mine[i:i+12].hex(), ref[i:i+12].hex()); sys.exit(1)
PY
