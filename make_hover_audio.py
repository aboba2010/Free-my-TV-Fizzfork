"""Synthesizes the ten original hover loops as seamless 12 s WAV files (16 kHz stereo).

Every loop has its own character, so the apps (and the space tabs) are easy to tell apart by ear:
  1 Meadow    - felt piano and a bright music box, 80 bpm, F major
  2 Lantern   - warm electric piano and pad, slow 60 bpm, A minor
  3 Harbor    - plucked harp arpeggios and soft piano in a 3/4 waltz, 90 bpm, D major
  4 Sundial   - marimba/kalimba groove with a soft shaker and thump, 100 bpm, G major pentatonic
  5 Snowfall  - sparse glass bells and an airy pad, slow 60 bpm, E minor
  6 Cabin     - low, cozy felt piano with a warm pad, 80 bpm, D minor
  7 Clouds    - airy flute over plucked harp, 90 bpm 3/4, B-flat major
  8 Glowstone - bright, upbeat kalimba with marimba bass and shaker, 120 bpm, A major pentatonic
  9 Cosmos    - weightless deep-space ambient: wide pads, sub drone, sonar pulse, solar wind and star-bells,
                50 bpm, D Dorian (the Movies and Shows tabs)
 10 Signal    - mysterious search radar: sparse minor pads, a slow scanning pulse, distant radar pings and
                echoing glass notes, 60 bpm, F-sharp minor (the Search tab)
Everything is synthesized from scratch (additive sine partials + noise) — no samples or existing melodies. Notes,
pads and the circular room reverb wrap around the loop end, so the last sample flows into the first without a cut;
HoverMusic plays them with AudioTrack looping (gapless).
"""
import os
import wave

import numpy as np

SR = 16000
DUR = 12.0
N = int(SR * DUR)
TAU = 2 * np.pi
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "src", "app", "assets", "audio")


def hz(m):
    return 440.0 * 2 ** ((m - 69) / 12.0)


def tvec(n):
    return np.arange(n, dtype=np.float64) / SR


def add(buf, sig, start):
    """Adds sig into buf starting at `start` seconds, wrapping around the loop end."""
    sig = np.asarray(sig, dtype=np.float64)
    if len(sig) > N:
        sig = sig[:N]
    elif len(sig) < N:
        sig = np.concatenate([sig, np.zeros(N - len(sig))])
    start_i = int(round(start * SR)) % N
    buf += np.roll(sig, start_i)


def put(dry, sig, t):
    add(dry[:, 0], sig[:, 0], t)
    add(dry[:, 1], sig[:, 1], t)


def put_pad(pad, sig, t):
    add(pad[:, 0], sig[:, 0], t)
    add(pad[:, 1], sig[:, 1], t)


def put_low(low, sig, t):
    add(low, sig, t)


def smooth_env(n, attack, release):
    """Raised-cosine attack and release, 1 in between: no clicks, no sudden swells."""
    t = tvec(n)
    dur = n / SR
    a = np.clip(t / max(1e-3, attack), 0.0, 1.0)
    r = np.clip((dur - t) / max(1e-3, release), 0.0, 1.0)
    return (0.5 - 0.5 * np.cos(np.pi * a)) * (0.5 - 0.5 * np.cos(np.pi * r))


def pan_gains(midi, width=0.55):
    p = np.clip((midi - 64) / 36.0, -width, width)
    a = (p + 1) * np.pi / 4
    return np.cos(a), np.sin(a)


# ------------------------------------------------------------------ instruments

def piano(midi, vel=0.7, dur=3.4, bright=0.72, decay=1.9, rng=None):
    """A soft felt piano note: inharmonic sine partials, two slightly detuned strings, a felt thump, long tail."""
    n = int(dur * SR)
    t = tvec(n)
    f0 = hz(midi)
    out_l = np.zeros(n)
    out_r = np.zeros(n)
    ring = decay * (1.0 + np.clip((64 - midi) / 40.0, -0.3, 0.6))
    inharm = 0.00035
    for k in range(1, 11):
        fk = f0 * k * np.sqrt(1.0 + inharm * k * k)
        if fk > 6800.0:
            break
        amp = (1.0 / k ** 1.45) * (bright ** (k - 1))
        if rng is not None:
            amp *= 1.0 + 0.10 * rng.uniform(-1, 1)
        d = ring / (1.0 + 0.42 * (k - 1))
        env = (1.0 - np.exp(-t / 0.007)) * np.exp(-t / d)
        p1 = rng.uniform(0, TAU) if rng is not None else 0.0
        p2 = rng.uniform(0, TAU) if rng is not None else 0.7
        det = 0.00055
        out_l += amp * env * np.sin(TAU * fk * (1.0 + det) * t + p1)
        out_r += amp * env * np.sin(TAU * fk * (1.0 - det) * t + p2)
    if rng is not None:
        thump_n = int(0.05 * SR)
        tt = tvec(thump_n)
        thump = rng.uniform(-1, 1, thump_n) * np.exp(-tt / 0.012) * (1 - np.exp(-tt / 0.002))
        thump = np.convolve(thump, np.ones(9) / 9.0, mode="same")
        out_l[:thump_n] += thump * 0.05
        out_r[:thump_n] += np.roll(thump, 5) * 0.05
    gl, gr = pan_gains(midi)
    env = smooth_env(n, 0.01, 0.45)
    return np.stack([out_l * env * gl, out_r * env * gr], axis=1) * (vel * 0.42)


def music_box(midi, vel=0.6, dur=2.4, rng=None):
    """A small glassy music-box tine: a pure tone with bright, quickly dying upper partials."""
    n = int(dur * SR)
    t = tvec(n)
    f0 = hz(midi)
    l = np.zeros(n)
    r = np.zeros(n)
    for mult, amp, dec in ((1.0, 1.0, 1.1), (2.0, 0.30, 0.55), (3.01, 0.14, 0.32), (4.12, 0.07, 0.20), (5.4, 0.03, 0.12)):
        f = f0 * mult
        if f > 7000:
            continue
        ph = rng.uniform(0, TAU) if rng is not None else 0.0
        env = (1 - np.exp(-t / 0.003)) * np.exp(-t / dec)
        l += amp * env * np.sin(TAU * f * t + ph)
        r += amp * env * np.sin(TAU * f * 1.0007 * t + ph + 0.6)
    gl, gr = pan_gains(midi, 0.45)
    env = smooth_env(n, 0.002, 0.25)
    return np.stack([l * env * gl, r * env * gr], axis=1) * (vel * 0.34)


def epiano(midi, vel=0.6, dur=3.3, rng=None, bell=0.22):
    """A soft Rhodes-like electric piano: gently FM-modulated sine with a slight tremolo."""
    n = int(dur * SR)
    t = tvec(n)
    f0 = hz(midi)
    ph = rng.uniform(0, 0.5) if rng is not None else 0.0
    idx = bell * np.exp(-t / 0.28) + 0.16
    mod = idx * np.sin(TAU * f0 * t + 0.4)
    wave = np.sin(TAU * f0 * t + mod + ph) + 0.14 * np.sin(TAU * 2 * f0 * t + 0.5)
    env = (1 - np.exp(-t / 0.008)) * np.exp(-t / 1.55)
    trem = 1 + 0.11 * np.sin(TAU * 4.1 * t + (rng.uniform(0, TAU) if rng is not None else 0.0))
    wave = wave * env * trem
    gl, gr = pan_gains(midi, 0.5)
    env2 = smooth_env(n, 0.004, 0.45)
    return np.stack([wave * env2 * gl, wave * env2 * gr], axis=1) * (vel * 0.40)


def pluck(midi, vel=0.6, dur=2.8, bright=0.55, rng=None):
    """A harp / nylon pluck: many harmonics with higher ones dying quickly, tiny inharmonicity."""
    n = int(dur * SR)
    t = tvec(n)
    f0 = hz(midi)
    l = np.zeros(n)
    r = np.zeros(n)
    for k in range(1, 13):
        f = f0 * k * (1 + 0.00012 * k * k)
        if f > 6500:
            break
        amp = (1.0 / k ** 1.15) * (bright ** (k - 1))
        d = (dur * 0.45) / (1 + 0.55 * (k - 1))
        env = (1 - np.exp(-t / 0.003)) * np.exp(-t / d)
        p1 = rng.uniform(0, TAU) if rng is not None else 0.0
        p2 = rng.uniform(0, TAU) if rng is not None else 0.9
        l += amp * env * np.sin(TAU * f * t + p1)
        r += amp * env * np.sin(TAU * f * 1.0009 * t + p2)
    gl, gr = pan_gains(midi, 0.6)
    env = smooth_env(n, 0.003, 0.35)
    return np.stack([l * env * gl, r * env * gr], axis=1) * (vel * 0.36)


def mallet(midi, vel=0.6, dur=1.7, rng=None, hard=1.0):
    """Marimba / kalimba: warm fundamental, the woody 4th harmonic and a tiny click."""
    n = int(dur * SR)
    t = tvec(n)
    f0 = hz(midi)
    wave = np.zeros(n)
    for mult, amp, dec in ((1.0, 1.0, 0.55 + 0.0015 * max(0, 72 - midi) * 30), (4.0, 0.30 * hard, 0.18), (9.2, 0.06 * hard, 0.055), (2.0, 0.08, 0.4)):
        f = f0 * mult
        if f > 7000:
            continue
        env = (1 - np.exp(-t / 0.0025)) * np.exp(-t / dec)
        wave += amp * env * np.sin(TAU * f * t + (rng.uniform(0, TAU) if rng is not None else 0.0))
    gl, gr = pan_gains(midi, 0.5)
    env = smooth_env(n, 0.002, 0.2)
    return np.stack([wave * env * gl, wave * env * gr], axis=1) * (vel * 0.42)


def bell(midi, vel=0.5, dur=3.9, rng=None):
    """A soft glass bell / celesta: inharmonic partials (1, 2, 2.76, 4.07, 5.4) with long ringing tails."""
    n = int(dur * SR)
    t = tvec(n)
    f0 = hz(midi)
    l = np.zeros(n)
    r = np.zeros(n)
    for mult, amp, dec in ((1.0, 1.0, 2.3), (2.0, 0.28, 1.3), (2.76, 0.20, 0.9), (4.07, 0.10, 0.55), (5.4, 0.06, 0.35)):
        f = f0 * mult
        if f > 7000:
            continue
        ph = rng.uniform(0, TAU) if rng is not None else 0.0
        env = (1 - np.exp(-t / 0.004)) * np.exp(-t / dec)
        l += amp * env * np.sin(TAU * f * t + ph)
        r += amp * env * np.sin(TAU * f * 1.0008 * t + ph + 0.8)
    gl, gr = pan_gains(midi, 0.55)
    env = smooth_env(n, 0.003, 0.4)
    return np.stack([l * env * gl, r * env * gr], axis=1) * (vel * 0.30)


def flute(midi, vel=0.55, dur=2.6, rng=None):
    """An airy soft flute: sine with a touch of 2nd/3rd harmonic, slow breathy attack and gentle vibrato."""
    n = int(dur * SR)
    t = tvec(n)
    f0 = hz(midi)
    vib = 1 + 0.0040 * np.sin(TAU * 5.1 * t + (rng.uniform(0, TAU) if rng is not None else 0.0)) * np.clip(t / 0.4, 0, 1)
    phase = TAU * f0 * np.cumsum(vib) / SR
    wave = np.sin(phase) + 0.16 * np.sin(2 * phase + 0.3) + 0.05 * np.sin(3 * phase + 0.8)
    if rng is not None:
        breath = rng.normal(0, 1, n)
        breath = np.convolve(breath, np.ones(7) / 7.0, mode="same")
        wave += 0.028 * breath * (0.3 + 0.7 * np.exp(-t / 1.2))
    env = smooth_env(n, 0.11, 0.28) * (1 - 0.18 * np.exp(-t / 0.25))
    gl, gr = pan_gains(midi, 0.35)
    return np.stack([wave * env * gl, wave * env * gr], axis=1) * (vel * 0.34)


def pad(freq, dur, rng, attack=0.9, release=1.3, detune=0.003, trem=0.0):
    n = int(dur * SR)
    t = tvec(n)
    s_l = np.zeros(n)
    s_r = np.zeros(n)
    for mult, amp in ((1, 1.0), (2, 0.16), (3, 0.04)):
        f = freq * mult
        if f > 2600:
            continue
        ph = rng.uniform(0, TAU)
        s_l += amp * 0.5 * np.sin(TAU * f * t + ph)
        s_r += amp * 0.5 * np.sin(TAU * f * (1 + detune) * t + ph * 0.6)
    if trem > 0:
        s_l *= 1.0 + trem * 0.16 * np.sin(TAU * 0.21 * t + rng.uniform(0, TAU))
        s_r *= 1.0 + trem * 0.16 * np.sin(TAU * 0.21 * t + rng.uniform(0, TAU))
    env = smooth_env(n, attack, release)
    return np.stack([s_l * env, s_r * env], axis=1)


def sub(freq, dur=3.2, decay=1.7):
    n = int(dur * SR)
    t = tvec(n)
    env = (1 - np.exp(-t / 0.09)) * np.exp(-t / decay) * smooth_env(n, 0.04, 0.5)
    return (np.sin(TAU * freq * t) + 0.08 * np.sin(TAU * freq * 2 * t)) * env


def shaker(vel=0.22, rng=None, dur=0.11):
    n = int(dur * SR)
    t = tvec(n)
    noise = rng.normal(0, 1, n)
    noise = noise - np.convolve(noise, np.ones(5) / 5.0, mode="same")     # thin it out: a bright small rattle
    env = (1 - np.exp(-t / 0.003)) * np.exp(-t / 0.035)
    sig = noise * env * vel * 0.32
    return np.stack([sig * 0.85, np.roll(sig, 3) * 1.0], axis=1)


def thump(vel=0.5, dur=0.5, freq=56.0):
    n = int(dur * SR)
    t = tvec(n)
    f = freq + 45 * np.exp(-t / 0.025)
    phase = TAU * np.cumsum(f) / SR
    env = (1 - np.exp(-t / 0.004)) * np.exp(-t / 0.11) * smooth_env(n, 0.002, 0.12)
    return (np.sin(phase) * env * vel).astype(np.float64)


def lowpass_circular(x, fc, order=4):
    """Zero-phase circular low-pass (the loop is treated as a period): keeps the loop seamless."""
    n = x.shape[0]
    f = np.fft.rfftfreq(n, 1.0 / SR)
    h = 1.0 / (1.0 + (f / fc) ** order)
    if x.ndim == 1:
        return np.fft.irfft(np.fft.rfft(x) * h, n=n)
    cols = [np.fft.irfft(np.fft.rfft(x[:, c]) * h, n=n) for c in range(x.shape[1])]
    return np.stack(cols, axis=1)


def reverb_ir(rng, seconds=2.4, decay=0.62, cut=3000.0):
    """A soft stereo room impulse (circular): decaying filtered noise with a short pre-delay, unit energy."""
    n = int(seconds * SR)
    t = tvec(n)
    ir = rng.normal(0.0, 1.0, (n, 2)) * np.exp(-t / decay)[:, None]
    ir[: int(0.018 * SR)] *= 0.0
    ir = lowpass_circular(ir, cut, order=2)
    ir = np.stack([ir[:, 0] + 0.25 * ir[:, 1], ir[:, 1] - 0.25 * ir[:, 0]], axis=1)
    energy = np.sqrt(np.sum(ir * ir, axis=0, keepdims=True))
    return ir / energy


def convolve_circular(x, ir):
    """Circular convolution of a stereo loop with a stereo impulse: reverb tails wrap and never click."""
    out = np.zeros_like(x)
    for c in range(2):
        out[:, c] = np.fft.irfft(np.fft.rfft(x[:, c]) * np.fft.rfft(ir[:, c], n=x.shape[0]), n=x.shape[0])
    return out


# ------------------------------------------------------------------ mixing

def build(rng, wet=0.36, cut=5600, pad_gain=0.105, sub_gain=0.085, peak=0.5):
    dry = np.zeros((N, 2))
    padb = np.zeros((N, 2))
    low = np.zeros(N)
    return dry, padb, low


def finish(rng, dry, padb, low, wet=0.36, cut=5600, pad_gain=0.105, sub_gain=0.085, peak=0.5, rt_decay=0.62):
    ir = reverb_ir(rng, decay=rt_decay)
    wetbuf = convolve_circular(dry, ir)
    mix = dry * 0.82 + wetbuf * wet + padb * pad_gain
    mix[:, 0] += low * sub_gain
    mix[:, 1] += low * sub_gain * 0.92
    mix = lowpass_circular(mix, cut, order=4)
    mix -= mix.mean(axis=0, keepdims=True)
    pk = np.max(np.abs(mix))
    if pk > 0:
        mix = mix / pk * peak
    mix = np.tanh(mix * 1.1) / 1.1
    return mix


# ------------------------------------------------------------------ the eight loops

def track_meadow(rng):
    """1 Meadow - felt piano + music box, 80 bpm, F major (bright morning)."""
    dry, padb, low = build(rng)
    beat, step = 0.75, 0.375
    bars = [  # bass, piano arpeggio notes, pad notes
        (41, [53, 57, 60, 65], [53, 57, 60, 65]),
        (50, [50, 57, 62, 65], [53, 57, 62, 65]),
        (46, [46, 53, 58, 62], [50, 53, 58, 62]),
        (48, [48, 55, 60, 64], [52, 55, 60, 64]),
    ]
    melody = [(0, 0, 77, .62), (0, 2, 81, .55), (0, 4, 77, .50), (0, 5, 79, .48), (0, 6, 81, .58),
              (1, 0, 81, .60), (1, 1, 79, .45), (1, 2, 77, .55), (1, 4, 74, .55), (1, 6, 77, .50),
              (2, 0, 77, .60), (2, 2, 82, .55), (2, 4, 81, .52), (2, 5, 79, .46), (2, 6, 77, .55),
              (3, 0, 79, .60), (3, 2, 76, .52), (3, 4, 79, .55), (3, 5, 84, .55), (3, 6, 79, .44), (3, 7, 76, .50)]
    arp_vel = (0.25, 0.20, 0.24, 0.20, 0.22, 0.18, 0.20, 0.18)
    for i, (bass, arp, padn) in enumerate(bars):
        t0 = i * 3.0
        for s in range(8):
            put(dry, piano(arp[(0, 1, 2, 3, 2, 1, 2, 3)[s] % len(arp)], arp_vel[s], 2.6, 0.72, 1.3, rng), t0 + s * step)
        for m in padn:
            put_pad(padb, pad(hz(m), 4.3, rng, trem=0.3), t0 - 0.55)
        put_low(low, sub(hz(bass)), t0)
    for (bar, st, note, vel) in melody:
        put(dry, music_box(note, vel, 2.3, rng), bar * 3.0 + st * step)
    return finish(rng, dry, padb, low, wet=0.35, cut=5800, pad_gain=0.10, sub_gain=0.08)


def track_lantern(rng):
    """2 Lantern - slow electric piano + pad, 60 bpm, A minor (warm late-evening chords)."""
    dry, padb, low = build(rng)
    bars = [  # bass, chord for comping, pad notes, comping hits (time, notes, vel), melody (time, note, vel)
        (33, [57, 60, 64, 67], [45, 52, 57, 60],
         [(0.0, [57, 60, 64, 67], .55), (1.5, [60, 64, 67, 72], .42), (2.5, [57, 64, 67, 71], .38)],
         [(0.5, 72, .50), (1.0, 76, .48), (2.0, 74, .50), (3.0, 72, .45)]),
        (41, [53, 57, 60, 64], [41, 48, 53, 57],
         [(0.0, [53, 57, 60, 64], .52), (1.5, [57, 60, 64, 69], .42), (2.5, [53, 60, 64, 67], .36)],
         [(0.5, 69, .52), (1.5, 72, .48), (2.5, 65, .48), (3.0, 69, .45)]),
        (36, [48, 55, 59, 64], [36, 48, 52, 55],
         [(0.0, [48, 55, 59, 64], .52), (1.5, [55, 59, 64, 67], .42), (2.5, [48, 55, 59, 62], .36)],
         [(0.5, 71, .50), (1.0, 76, .50), (2.0, 79, .52), (3.0, 76, .42)]),
    ]
    for i, (bass, chord, padn, hits, mel) in enumerate(bars):
        t0 = i * 4.0
        for (ht, notes, vel) in hits:
            for m in notes:
                put(dry, epiano(m, vel, 3.4, rng, bell=0.20), t0 + ht)
        for (mt, m, vel) in mel:
            put(dry, epiano(m, vel * 1.15, 2.9, rng, bell=0.34), t0 + mt)
        for m in padn:
            put_pad(padb, pad(hz(m), 5.4, rng, attack=1.2, release=1.6, trem=0.35), t0 - 0.8)
        put_low(low, sub(hz(bass), 4.4, 2.0), t0)
    return finish(rng, dry, padb, low, wet=0.42, cut=5000, pad_gain=0.11, sub_gain=0.085, rt_decay=0.75)


def track_harbor(rng):
    """3 Harbor - plucked harp + soft piano in a 3/4 waltz, 90 bpm, D major."""
    dry, padb, low = build(rng)
    bar = 2.0
    bars = [  # bass, pluck chord (6 arpeggio notes), pad notes, melody (time in bar, note, vel)
        (38, [50, 57, 62, 66, 69, 74], [50, 57, 62, 66], [(0.5, 74, .58), (1.25, 78, .50)]),
        (35, [47, 54, 59, 62, 66, 71], [47, 54, 59, 62], [(0.5, 71, .55), (1.25, 74, .50)]),
        (43, [43, 50, 55, 59, 62, 67], [43, 50, 55, 59], [(0.5, 67, .55), (1.0, 71, .50), (1.5, 74, .50)]),
        (45, [45, 52, 57, 61, 64, 69], [45, 52, 57, 61], [(0.5, 73, .55), (1.25, 76, .55)]),
        (38, [50, 57, 62, 66, 69, 74], [50, 57, 62, 66], [(0.5, 78, .60), (1.25, 74, .50)]),
        (40, [40, 47, 52, 55, 59, 64], [40, 47, 52, 55], [(0.5, 76, .55), (1.25, 71, .50)]),
    ]
    for i, (bass, notes, padn, mel) in enumerate(bars):
        t0 = i * bar
        for j, m in enumerate(notes):
            vel = 0.56 if j in (0, 3) else 0.42
            put(dry, pluck(m, vel, 2.5, 0.60, rng), t0 + j * (bar / 6.0))
        for m in padn:
            put_pad(padb, pad(hz(m), 3.1, rng, attack=0.8, release=1.2, trem=0.2), t0 - 0.4)
        for (mt, m, vel) in mel:
            put(dry, piano(m, vel, 3.0, 0.70, 1.7, rng), t0 + mt)
        put_low(low, sub(hz(bass), 2.8, 1.4), t0)
    return finish(rng, dry, padb, low, wet=0.40, cut=6000, pad_gain=0.085, sub_gain=0.075)


def track_sundial(rng):
    """4 Sundial - marimba / kalimba groove with shaker and soft thump, 100 bpm, G major pentatonic."""
    dry, padb, low = build(rng)
    beat, bar, eighth = 0.6, 2.4, 0.3
    roots = [43, 40, 36, 38, 43]     # G, Em, C, D, G
    padch = [[55, 59, 62, 67], [52, 55, 59, 64], [48, 52, 55, 60], [50, 54, 57, 62], [55, 59, 62, 67]]
    melody = [(0, 0.0, 74, .60), (0, 0.3, 76, .42), (0, 0.9, 74, .45), (0, 1.2, 71, .50), (0, 1.8, 69, .48),
              (1, 0.0, 71, .55), (1, 0.6, 74, .42), (1, 0.9, 76, .50), (1, 1.5, 74, .45), (1, 1.8, 71, .42),
              (2, 0.0, 76, .55), (2, 0.3, 79, .45), (2, 0.9, 76, .42), (2, 1.2, 74, .45), (2, 1.8, 71, .45),
              (3, 0.0, 74, .58), (3, 0.3, 71, .42), (3, 0.6, 69, .46), (3, 1.2, 71, .45), (3, 1.5, 74, .45), (3, 1.8, 76, .48),
              (4, 0.0, 79, .58), (4, 0.6, 76, .45), (4, 0.9, 74, .45), (4, 1.5, 76, .48), (4, 1.8, 74, .42)]
    ost = (12, 19, 24, 19, 12, 19, 24, 19)
    for i, root in enumerate(roots):
        t0 = i * bar
        for j in range(8):
            vel = 0.56 if j in (0, 4) else 0.38
            put(dry, mallet(root + ost[j], vel, 1.3, rng, hard=0.9), t0 + j * eighth)
        for j in range(8):
            put(dry, shaker(0.30 if j % 2 == 0 else 0.19, rng), t0 + j * eighth)
        put_low(low, thump(0.52, 0.45, 54), t0)
        put_low(low, thump(0.36, 0.4, 54), t0 + 2 * beat)
        put_low(low, sub(hz(root), 2.2, 1.0), t0)
        for m in padch[i]:
            put_pad(padb, pad(hz(m), 3.0, rng, attack=0.6, release=1.0, trem=0.25), t0 - 0.3)
    for (b, t, m, vel) in melody:
        put(dry, mallet(m, vel, 1.6, rng, hard=1.15), b * bar + t)
        if vel >= 0.55:
            put(dry, music_box(m + 12, vel * 0.55, 1.6, rng), b * bar + t)
    return finish(rng, dry, padb, low, wet=0.30, cut=6200, pad_gain=0.075, sub_gain=0.10, rt_decay=0.5)


def track_snowfall(rng):
    """5 Snowfall - sparse glass bells + airy pad, slow 60 bpm, E minor (icy and spacious)."""
    dry, padb, low = build(rng)
    bars = [  # bass, pad notes, bells (time in 4s bar, note, vel)
        (40, [52, 55, 59, 64], [(0.0, 83, .50), (1.5, 79, .42), (2.5, 76, .44)]),
        (36, [48, 52, 55, 59], [(0.0, 76, .46), (1.0, 79, .42), (2.0, 83, .46), (3.0, 86, .40)]),
        (45, [45, 52, 55, 60], [(0.0, 81, .46), (1.5, 79, .40), (2.5, 76, .44), (3.25, 74, .40)]),
    ]
    sparkles = [(0.75, 88, .22), (1.9, 91, .18), (2.9, 88, .20),
                (4.6, 95, .18), (5.5, 88, .16), (7.2, 91, .18),
                (8.4, 88, .18), (9.9, 83, .16), (10.75, 88, .20)]
    for i, (bass, padn, bells) in enumerate(bars):
        t0 = i * 4.0
        for m in padn:
            put_pad(padb, pad(hz(m), 5.6, rng, attack=1.5, release=1.8, detune=0.004, trem=0.3), t0 - 0.9)
        for (bt, m, vel) in bells:
            put(dry, bell(m, vel, 3.8, rng), t0 + bt)
        put_low(low, sub(hz(bass), 4.6, 2.2), t0)
    for (t, m, vel) in sparkles:
        put(dry, music_box(m, vel, 2.2, rng), t)
    return finish(rng, dry, padb, low, wet=0.50, cut=5200, pad_gain=0.13, sub_gain=0.085, rt_decay=0.9)


def track_cabin(rng):
    """6 Cabin - low, cozy felt piano with warm pad, 80 bpm, D minor (solo piano character)."""
    dry, padb, low = build(rng)
    step = 0.375
    bars = [  # bass, left-hand arpeggio, pad notes, melody (time in 3s bar, note, vel)
        (38, [50, 57, 60, 65, 60, 57, 60, 53], [50, 57, 62, 65], [(0.0, 62, .62), (1.5, 65, .55), (2.25, 69, .58)]),
        (43, [43, 50, 55, 59, 62, 65, 62, 59], [47, 53, 59, 62], [(0.0, 71, .58), (1.5, 69, .52), (2.25, 65, .55)]),
        (46, [46, 53, 58, 62, 65, 62, 58, 53], [46, 53, 58, 62], [(0.0, 69, .58), (1.5, 65, .52), (2.25, 62, .55)]),
        (45, [45, 52, 57, 60, 64, 60, 57, 52], [45, 52, 57, 60], [(0.0, 64, .58), (1.5, 62, .50), (2.25, 60, .54), (2.6, 69, .44)]),
    ]
    arp_vel = (0.42, 0.30, 0.34, 0.30, 0.36, 0.28, 0.32, 0.26)
    for i, (bass, arp, padn, mel) in enumerate(bars):
        t0 = i * 3.0
        for s, m in enumerate(arp):
            put(dry, piano(m, arp_vel[s], 2.7, 0.65, 1.7, rng), t0 + s * step)
        for m in padn:
            put_pad(padb, pad(hz(m), 4.2, rng, attack=1.0, release=1.4, trem=0.4), t0 - 0.55)
        for (mt, m, vel) in mel:
            put(dry, piano(m, vel, 3.1, 0.70, 2.0, rng), t0 + mt)
        put_low(low, sub(hz(bass), 3.2, 1.6), t0)
    return finish(rng, dry, padb, low, wet=0.40, cut=4600, pad_gain=0.12, sub_gain=0.09, rt_decay=0.72)


def track_clouds(rng):
    """7 Clouds - airy flute over plucked harp and pad, 90 bpm 3/4, B-flat major."""
    dry, padb, low = build(rng)
    bar = 2.0
    bars = [  # bass, harp chord, pad notes, flute melody (time in bar, note, vel, length)
        (34, [46, 53, 58, 62, 65, 70], [46, 53, 58, 62], [(0.15, 74, .52, 1.4), (1.25, 70, .45, 0.9)]),
        (43, [43, 50, 55, 58, 62, 67], [43, 50, 55, 58], [(0.15, 71, .48, 1.3), (1.05, 74, .45, 1.1)]),
        (39, [39, 46, 51, 55, 58, 63], [39, 46, 51, 55], [(0.15, 75, .50, 1.4), (1.25, 74, .42, 0.9)]),
        (41, [41, 48, 53, 57, 60, 65], [41, 48, 53, 57], [(0.15, 72, .48, 1.1), (1.0, 74, .45, 0.7), (1.5, 77, .48, 0.9)]),
        (34, [46, 53, 58, 62, 65, 70], [46, 53, 58, 62], [(0.15, 82, .50, 1.5), (1.25, 77, .42, 0.9)]),
        (43, [43, 50, 55, 58, 62, 67], [43, 50, 55, 58], [(0.15, 79, .46, 1.2), (1.05, 77, .42, 0.6), (1.5, 74, .42, 0.8)]),
    ]
    for i, (bass, notes, padn, mel) in enumerate(bars):
        t0 = i * bar
        for j, m in enumerate(notes):
            put(dry, pluck(m, 0.52 if j in (0, 3) else 0.38, 2.4, 0.52, rng), t0 + j * (bar / 6.0))
        for m in padn:
            put_pad(padb, pad(hz(m), 3.2, rng, attack=0.9, release=1.3, detune=0.004, trem=0.2), t0 - 0.45)
        for (mt, m, vel, length) in mel:
            put(dry, flute(m, vel, length, rng), t0 + mt)
        put_low(low, sub(hz(bass), 2.8, 1.4), t0)
    return finish(rng, dry, padb, low, wet=0.48, cut=5600, pad_gain=0.12, sub_gain=0.075, rt_decay=0.85)


def track_glowstone(rng):
    """8 Glowstone - bright, upbeat kalimba with marimba bass and shaker, 120 bpm, A major pentatonic."""
    dry, padb, low = build(rng)
    bar, eighth = 2.0, 0.25
    roots = [45, 42, 38, 40, 45, 40]     # A, F#m, D, E, A, E
    padch = [[57, 61, 64, 69], [54, 57, 61, 66], [50, 54, 57, 62], [52, 56, 59, 64], [57, 61, 64, 69], [52, 56, 59, 64]]
    melody = [(0, 0.0, 76, .60), (0, 0.25, 78, .45), (0, 0.5, 81, .52), (0, 0.75, 78, .42), (0, 1.0, 76, .50), (0, 1.5, 73, .45),
              (1, 0.0, 81, .55), (1, 0.25, 78, .42), (1, 0.5, 76, .50), (1, 0.75, 73, .42), (1, 1.0, 71, .48), (1, 1.5, 69, .45),
              (2, 0.0, 73, .55), (2, 0.25, 76, .45), (2, 0.5, 78, .50), (2, 0.75, 76, .42), (2, 1.0, 73, .48), (2, 1.25, 71, .42), (2, 1.5, 69, .45),
              (3, 0.0, 71, .55), (3, 0.25, 73, .42), (3, 0.5, 76, .50), (3, 0.75, 78, .45), (3, 1.0, 76, .48), (3, 1.5, 73, .45),
              (4, 0.0, 81, .60), (4, 0.25, 78, .44), (4, 0.5, 76, .50), (4, 0.75, 78, .42), (4, 1.0, 81, .55), (4, 1.5, 85, .45),
              (5, 0.0, 83, .55), (5, 0.25, 81, .42), (5, 0.5, 78, .48), (5, 0.75, 76, .45), (5, 1.0, 73, .48), (5, 1.5, 76, .45)]
    ost = (12, 19, 24, 19, 12, 19, 24, 19)
    for i, root in enumerate(roots):
        t0 = i * bar
        # Light plucked arpeggio instead of Sundial's percussive marimba: Glowstone is the airy, sparkling one.
        for j in range(8):
            vel = 0.50 if j in (0, 4) else 0.34
            put(dry, pluck(root + ost[j], vel, 1.4, 0.62, rng), t0 + j * eighth)
        put_low(low, thump(0.30, 0.36, 58), t0)
        put_low(low, sub(hz(root), 2.0, 0.9), t0)
        for m in padch[i]:
            put_pad(padb, pad(hz(m), 2.8, rng, attack=0.5, release=0.9, trem=0.25), t0 - 0.25)
    for (b, t, m, vel) in melody:
        put(dry, mallet(m, vel, 1.5, rng, hard=1.2), b * bar + t)
        if vel >= 0.52:
            put(dry, music_box(m + 12, vel * 0.5, 1.5, rng), b * bar + t)
    return finish(rng, dry, padb, low, wet=0.34, cut=6500, pad_gain=0.07, sub_gain=0.09, rt_decay=0.5)


def space_wind(rng, cutoff=1700.0):
    """A slow breathing stereo 'solar wind': circular band-limited noise with one soft swell per loop."""
    t = tvec(N)
    noise = rng.normal(0.0, 1.0, (N, 2))
    f = np.fft.rfftfreq(N, 1.0 / SR)
    h = (1.0 / (1.0 + (f / cutoff) ** 2.2)) * (1.0 - 1.0 / (1.0 + (f / 80.0) ** 2))
    l = np.fft.irfft(np.fft.rfft(noise[:, 0]) * h, n=N)
    r = np.fft.irfft(np.fft.rfft(noise[:, 1]) * h, n=N)
    env = 0.30 + 0.70 * (0.5 - 0.5 * np.cos(TAU * t / DUR))
    w = np.stack([l * env, r * env], axis=1)
    return w / (np.max(np.abs(w)) + 1e-9)


def sonar(freq=55.0, dur=2.6, vel=0.5):
    """A deep, soft sonar pulse: a gently falling sine with a faint octave shimmer and a long round tail."""
    n = int(dur * SR)
    t = tvec(n)
    f = freq * (1.0 - 0.035 * np.exp(-t / 0.09))
    ph = TAU * np.cumsum(f) / SR
    wave = np.sin(ph) + 0.20 * np.sin(2.004 * ph)
    env = (1 - np.exp(-t / 0.014)) * np.exp(-t / 0.62) * smooth_env(n, 0.005, 0.7)
    return wave * env * vel


def track_cosmos(rng):
    """9 Cosmos - weightless deep-space ambient: slow pads, sub drone, sonar pulses, solar wind and glittering
    star-bells, 50 bpm, D Dorian (4 bars of 3 s)."""
    dry, padb, low = build(rng)
    bar = 3.0
    chords = [  # pad notes, bass root, star-bell arpeggio (8 eighths), high bell (time in bar, note, vel)
        ([50, 57, 62, 64, 65, 69], 38, [74, 81, 77, 86, 81, 77, 84, 81], [(1.35, 93, .20), (2.45, 88, .16)]),
        ([47, 55, 59, 62, 67, 74], 43, [71, 79, 74, 83, 79, 74, 81, 79], [(1.20, 91, .18), (2.55, 86, .16)]),
        ([46, 53, 57, 62, 65, 69], 34, [70, 77, 74, 81, 77, 74, 82, 77], [(1.50, 93, .20), (2.35, 89, .16)]),
        ([48, 55, 60, 62, 64, 67], 36, [72, 79, 76, 84, 79, 76, 86, 79], [(1.25, 91, .18), (2.50, 88, .18)]),
    ]
    for i, (notes, root, arp, highs) in enumerate(chords):
        t0 = i * bar
        for m in notes:
            put_pad(padb, pad(hz(m), 4.8, rng, attack=1.25, release=1.7, detune=0.0045, trem=0.35), t0 - 0.75)
        put_low(low, sub(hz(root), 5.2, 2.8), t0)
        put_low(low, sonar(55.0 if i % 2 == 0 else 49.0, 2.6, 0.42), t0)
        for j, m in enumerate(arp):
            vel = 0.30 if j in (0, 4) else 0.19
            put(dry, music_box(m, vel, 3.1, rng), t0 + 0.1875 + j * 0.375)
        for (ht, m, vel) in highs:
            put(dry, bell(m, vel, 4.4, rng), t0 + ht)
    padb += space_wind(rng) * 0.85
    return finish(rng, dry, padb, low, wet=0.58, cut=4800, pad_gain=0.17, sub_gain=0.13, rt_decay=1.35)


def track_signal(rng):
    """10 Signal - mysterious search radar: sparse minor pads, a slow scanning pulse, distant radar pings and
    echoing glass notes, 60 bpm, F-sharp minor (6 bars of 2 s, a mysterious bII lift in the middle)."""
    dry, padb, low = build(rng)
    bar = 2.0
    chords = [  # pad notes, bass root, radar ping note, glass arp (8 eighths), echo bell (time, note, vel)
        ([54, 57, 61, 66, 69], 42, 90, [78, 85, 81, 85, 78, 73, 78, 81], [(1.15, 94, .20)]),
        ([50, 57, 62, 66, 69], 38, 86, [74, 81, 78, 86, 81, 78, 74, 81], [(0.85, 93, .18), (1.55, 90, .15)]),
        ([47, 54, 59, 62, 66], 35, 83, [71, 78, 74, 83, 78, 74, 71, 78], [(1.25, 91, .19)]),
        ([49, 56, 61, 64, 68], 37, 85, [73, 80, 76, 85, 80, 76, 73, 80], [(0.95, 92, .18), (1.60, 88, .15)]),
        ([54, 57, 61, 66, 69], 42, 90, [78, 85, 81, 85, 78, 73, 78, 85], [(1.20, 94, .20), (1.65, 90, .15)]),
        ([50, 57, 62, 66, 69], 38, 86, [74, 81, 78, 86, 81, 78, 74, 81], [(1.10, 93, .18)]),
    ]
    for i, (notes, root, ping, arp, echoes) in enumerate(chords):
        t0 = i * bar
        for m in notes:
            put_pad(padb, pad(hz(m), 3.6, rng, attack=1.0, release=1.35, detune=0.005, trem=0.42), t0 - 0.5)
        put_low(low, sub(hz(root), 2.9, 1.5), t0)
        # slow scanning pulse: a soft plucked fifth every half second, like a radar sweep
        for j in range(4):
            put(dry, pluck(root + (19 if j % 2 == 0 else 24), 0.20 if j in (0, 2) else 0.14, 1.5, 0.46, rng),
                    t0 + 0.125 + j * 0.5)
        # distant radar ping and glassy echoes
        put(dry, bell(ping, 0.20, 3.8, rng), t0 + 0.35)
        for j, m in enumerate(arp):
            vel = 0.22 if j in (0, 4) else 0.14
            put(dry, music_box(m, vel, 2.8, rng), t0 + 0.25 + j * 0.25)
        for (et, m, vel) in echoes:
            put(dry, bell(m, vel, 3.4, rng), t0 + et)
        # low sonar under the first beat: searching the dark
        put_low(low, sonar(61.7 if i % 2 == 0 else 55.0, 2.6, 0.28), t0)
    padb += space_wind(rng, cutoff=1100.0) * 0.55
    return finish(rng, dry, padb, low, wet=0.56, cut=4400, pad_gain=0.16, sub_gain=0.12, rt_decay=1.20)


TRACKS = [
    ("Meadow", 101, track_meadow),
    ("Lantern", 202, track_lantern),
    ("Harbor", 303, track_harbor),
    ("Sundial", 404, track_sundial),
    ("Snowfall", 505, track_snowfall),
    ("Cabin", 606, track_cabin),
    ("Clouds", 707, track_clouds),
    ("Glowstone", 808, track_glowstone),
    ("Cosmos", 909, track_cosmos),
    ("Signal", 1010, track_signal),
]


def write_wav(path, stereo):
    data = np.clip(stereo, -1.0, 1.0)
    pcm = np.round(data * 32767.0).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())


def main():
    os.makedirs(OUT, exist_ok=True)
    total = 0
    for i, (name, seed, fn) in enumerate(TRACKS, 1):
        rng = np.random.default_rng(seed)
        mix = fn(rng)
        path = os.path.join(OUT, "hover_%d.wav" % i)
        write_wav(path, mix)
        size = os.path.getsize(path)
        total += size
        jump = float(np.max(np.abs(mix[0] - mix[-1])))
        typ = float(np.percentile(np.abs(np.diff(mix, axis=0)), 95))
        print("%d %-10s %6.1f KB  seam-jump %.4f (p95 step %.4f)  peak %.2f  rms %.3f" % (
            i, name, size / 1024.0, jump, typ, float(np.max(np.abs(mix))), float(np.sqrt(np.mean(mix ** 2)))))
    print("total %.2f MB" % (total / 1048576.0))


if __name__ == "__main__":
    main()
