#!/usr/bin/env python3
"""Generate the synthesized sound effects for Magic Doodle.

Every sound here is generated from pure Python stdlib (no external assets
and no recordings), so the output is fully reproducible and free to
redistribute inside the app.

Outputs into app/src/main/res/raw/:
  tap.wav       soft blip for button presses
  shimmer.wav   gentle upward glissando (rainbow brush)
  twinkle.wav   soft bell chime (starlight brush)
  sparkle.wav   bright magic-wand arpeggio (sparkle brush)
  clear.wav     whoosh + sparkle tail (shake or trash button to clear)
"""
import math, os, random, struct, wave

SR = 44100
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res", "raw")

# Fixed seed keeps the generated files byte-for-byte reproducible.
random.seed(20260101)


def write_wav(name, samples):
    peak = max(1e-9, max(abs(s) for s in samples))
    norm = 0.85 / peak
    with wave.open(os.path.join(OUT, name), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(b"".join(
            struct.pack("<h", max(-32767, min(32767, int(s * norm * 32767))))
            for s in samples))


def tap(dur=0.12, decay=26, freq=680):
    n = int(SR * dur)
    out = []
    phase = 0.0
    for i in range(n):
        t = i / SR
        env = math.exp(-t * decay) * min(1.0, t / 0.004)
        phase += 2 * math.pi * freq / SR
        v = math.sin(phase) + 0.35 * math.sin(2 * phase)
        out.append(0.9 * env * v)
    return out


def shimmer(dur=0.40, f0=440.0, f1=1760.0):
    """Two-octave upward glide: the rainbow sweeping past."""
    n = int(SR * dur)
    out = []
    phase = 0.0
    for i in range(n):
        t = i / SR
        p = t / dur
        f = f0 * (f1 / f0) ** p
        phase += 2 * math.pi * f / SR
        env = math.exp(-t * 3.5) * min(1.0, t / 0.01)
        v = math.sin(phase) + 0.30 * math.sin(2 * phase) + 0.15 * math.sin(3 * phase)
        out.append(0.7 * env * v)
    return out


def twinkle(dur=0.60):
    """Bell-like chime: a few inharmonic partials with different decays."""
    n = int(SR * dur)
    base = 1174.66  # D6
    partials = [(1.0, 6.0, 1.00), (2.0, 9.0, 0.50),
                (3.01, 13.0, 0.28), (4.2, 17.0, 0.16)]
    out = []
    for i in range(n):
        t = i / SR
        v = 0.0
        for ratio, dec, amp in partials:
            v += amp * math.exp(-t * dec) * math.sin(2 * math.pi * base * ratio * t)
        env = min(1.0, t / 0.003)
        out.append(0.75 * env * v)
    return out


def sparkle(dur=0.55):
    """Quick ascending arpeggio, like a magic wand being waved."""
    n = int(SR * dur)
    out = [0.0] * n
    notes = [(0.00, 880.00), (0.06, 1108.73), (0.12, 1318.51),
             (0.18, 1760.00), (0.26, 2093.00)]
    note_dur = 0.20
    for start, f in notes:
        s0 = int(start * SR)
        m = int(note_dur * SR)
        for j in range(m):
            idx = s0 + j
            if idx >= n:
                break
            t = j / SR
            env = math.exp(-t * 15) * min(1.0, t / 0.003)
            v = math.sin(2 * math.pi * f * t) + 0.30 * math.sin(4 * math.pi * f * t)
            out[idx] += 0.55 * env * v
    return out


def clear(dur=0.80):
    """Whoosh (swept low-passed noise) followed by a sparkle tail."""
    n = int(SR * dur)
    out = [0.0] * n

    whoosh = int(0.45 * SR)
    y = 0.0
    for i in range(whoosh):
        t = i / SR
        p = t / 0.45
        # cutoff rises then falls -> a classic whoosh
        fc = 300.0 + 5000.0 * p if p < 1.0 else max(500.0, 5300.0 - 4000.0 * (p - 1.0))
        alpha = 1.0 - math.exp(-2 * math.pi * fc / SR)
        y += alpha * (random.uniform(-1.0, 1.0) - y)
        env = math.exp(-t * 4.5) * min(1.0, t / 0.01)
        out[i] += 0.5 * env * y

    for start, f in [(0.42, 1318.51), (0.50, 1760.00), (0.58, 2093.00)]:
        s0 = int(start * SR)
        m = int(0.20 * SR)
        for j in range(m):
            idx = s0 + j
            if idx >= n:
                break
            t = j / SR
            env = math.exp(-t * 14) * min(1.0, t / 0.003)
            out[idx] += 0.5 * env * math.sin(2 * math.pi * f * t)
    return out


os.makedirs(OUT, exist_ok=True)
write_wav("tap.wav", tap())
write_wav("shimmer.wav", shimmer())
write_wav("twinkle.wav", twinkle())
write_wav("sparkle.wav", sparkle())
write_wav("clear.wav", clear())
print("wrote: tap.wav shimmer.wav twinkle.wav sparkle.wav clear.wav")
