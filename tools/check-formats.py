#!/usr/bin/env python3
"""Looks for a fault of the Hexagon compiler in the programs for the AI processor: a number that is read in another format than it was written in.

    hexagon-llvm-objdump -d --no-show-raw-insn libggml-htp-v81.so | python3 tools/check-formats.py

The processor calculates in its own formats (qf32, qf16) and the results have to be turned into normal ones (sf, hf) once. For v81 the compiler
once did that twice, and turning 16 into 32 bits gave nonsense for rows that don't fill a register. This follows every path through each function
and remembers the format of each vector register. It reports a read only when the register holds the other format on every path, because
registers are also filled from memory, where nobody can see the format. Ends with 1 if it finds something.
"""
import collections
import re
import sys

OTHER = {"qf32": "sf", "sf": "qf32", "qf16": "hf", "hf": "qf16"}
UNKNOWN = frozenset("?")


def functions(lines):
    """Gives (name, [(address, text of one packet)])."""
    name, packets, packet = None, [], None
    for line in lines:
        head = re.match(r"^[0-9a-f]+ <(.+)>:", line)
        if head:
            if name:
                yield name, packets
            name, packets, packet = head.group(1), [], None
            continue
        step = re.match(r"^\s*([0-9a-f]+):\s(.*)$", line)
        if not step or not name:
            continue
        if packet is None:
            packet = [int(step.group(1), 16), ""]
        packet[1] += step.group(2) + "\n"
        if "}" in step.group(2):
            packets.append(tuple(packet))
            packet = None
    if name:
        yield name, packets


def effects(text):
    """Gives the reads (register, format, step) and the writes (register, format, only sometimes) of a packet."""
    reads, writes = [], []
    now = {r for pair in re.findall(r"\bv(\d+)(?::(\d+))?\.(?:cur|tmp) = ", text) for r in pair if r}
    for step in re.split(r"[;\n{}]", text):
        step = step.strip()
        body = re.sub(r"^if \(.*?\) ?", "", step)
        write = re.match(r"^v(\d+)(?::(\d+))?(?:\.(\w+))? (\+=|-=|=|\^=|\|=|&=) (.*)$", body)
        source = body.split(" = ", 1)[1] if " = " in body else ""
        if write:
            high, low, form, how, source = write.groups()
            for register in filter(None, (high, low)):
                writes.append((int(register), form if form in OTHER else "?", step != body or how != "="))
                if how != "=" and form in OTHER:
                    reads.append((int(register), form, step))
        for high, low, form in re.findall(r"\bv(\d+)(?::(\d+))?\.(qf32|sf|qf16|hf)\b", source):
            reads += [(int(r), form, step) for r in (high, low) if r and r not in now]  # "now" came from memory in this packet
    return reads, writes


def following(packets):
    """Gives the packets that can come after each one. Jumps through a register are left out."""
    index = {address: i for i, (address, _) in enumerate(packets)}
    after, loops = [[] for _ in packets], {}
    for i, (_, text) in enumerate(packets):
        ends = False
        for loop, address in re.findall(r"loop([01])\(0x([0-9a-f]+)", text):
            loops[loop] = int(address, 16)
        for step in re.split(r"[;\n]", text):
            jump = re.search(r"\bjump(?::\w+)? 0x([0-9a-f]+)", step)
            if jump and int(jump.group(1), 16) in index:
                after[i].append(index[int(jump.group(1), 16)])
            if (jump or re.search(r"\bjumpr|dealloc_return", step)) and "if (" not in step:
                ends = True
        if not ends and i + 1 < len(packets):
            after[i].append(i + 1)
        for loop in "01":
            if (f":endloop{loop}" in text or ":endloop01" in text) and loops.get(loop) in index:
                after[i].append(index[loops[loop]])
    return after


def faults(packets):
    after, steps = following(packets), [effects(text) for _, text in packets]
    state = [None] * len(packets)
    if packets:
        state[0] = [UNKNOWN] * 32
    work = collections.deque([0] if packets else [])
    while work:
        i = work.popleft()
        now = [UNKNOWN] * 32 if re.search(r"\bcallr? ", packets[i][1]) else list(state[i])
        written = {}
        for register, form, sometimes in steps[i][1]:
            if register < 32:
                forms, always = written.get(register, (frozenset(), False))
                written[register] = (forms | {form}, always or not sometimes)
        for register, (forms, always) in written.items():
            now[register] = forms if always else forms | now[register]
        for j in after[i]:
            both = [a | b for a, b in zip(now, state[j])] if state[j] else now
            if both != state[j]:
                state[j] = both
                work.append(j)
    for i, (address, _) in enumerate(packets):
        for register, form, step in steps[i][0]:
            if state[i] and register < 32 and state[i][register] == {OTHER[form]}:
                yield address, step


def main():
    count, found = 0, 0
    for name, packets in functions(sys.stdin):
        count += 1
        for address, step in faults(packets):
            found += 1
            print(f"{name} at {address:#x}: {step}")
    if not count:
        print("nothing to read", file=sys.stderr)
        return 2
    print(f"{count} functions, {found} numbers read in the wrong format")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
