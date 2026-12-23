"""Synthesizes eight original, calm, Minecraft-style "hover" piano loops as seamless 12 s WAV files.

Everything is generated from scratch with pure sine partials, in the spirit of a quiet block-game soundtrack: soft
felt piano melody, broken left-hand chords, a warm pad, a touch of sub and a circular room reverb. No samples, no
existing melodies. Every note, echo and reverb tail is added circularly (wrapped around the loop end), so the last
sample flows straight into the first and the 12 s loop is seamless.
"""
import os
import wave

import numpy as np

SR = 16000
DUR = 12.0
N = int(SR * DUR)
TAU = 2 * np.pi
BEAT = DUR / 16.0          # 80 bpm: 4 bars of 4/4 fill the loop
BAR = BEAT * 4.0
STEP = BEAT / 2.0          # melody grid: 8th notes (32 steps)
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


def piano(midi, vel=0.7, dur=3.4, bright=0.72, decay=1.9, rng=None):
    """A soft felt piano note: inharmonic sine partials, two slightly detuned strings, a felt thump, long tail."""
    n = int(dur * SR)
    t = tvec(n)
    f0 = hz(midi)
    out_l = np.zeros(n)
    out_r = np.zeros(n)
    # higher strings ring shorter, lower ones longer; darker timbre (bright < 1) kills upper partials faster
    ring = decay * (1.0 + np.clip((64 - midi) / 40.0, -0.3, 0.6))
    inharm = 0.00035
    pl = pr = 0.0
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
    # felt hammer: a tiny, dark thump at the very start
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


def lowpass_circular(x, fc, order=4):
    """Zero-phase circular low-pass (the loop is treated as a period): keeps the loop seamless."""
    n = x.shape[0]
    f = np.fft.rfftfreq(n, 1.0 / SR)
    h = 1.0 / (1.0 + (f / fc) ** order)
    if x.ndim == 1:
        return np.fft.irfft(np.fft.rfft(x) * h, n=n)
    cols = [np.fft.irfft(np.fft.rfft(x[:, c]) * h, n=n) for c in range(x.shape[1])]
    return np.stack(cols, axis=1)


def reverb_ir(rng, seconds=2.1, decay=0.55, cut=2800.0):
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


# Each track: 4 bars (bass note, left-hand broken chord notes, pad chord notes) plus a sparse, singable melody on the
# 8th-note grid: (bar, step in bar, midi note, velocity). Bar = 8 steps = 3 s.
def bars(*items):
    return list(items)


TRACKS = [
    dict(name="Meadow", seed=101, bright=0.74, pad_amp=0.105, sub_amp=0.085, wet=0.36, cut=5600, arp=(0.30, 0.24, 0.28, 0.22, 0.26, 0.20, 0.24, 0.20),
         bars=bars((36, [48, 55, 64, 67], [60, 64, 67, 71]),
                   (33, [45, 52, 60, 64], [57, 60, 64, 67]),
                   (41, [53, 57, 60, 64], [57, 60, 64, 65]),
                   (43, [55, 59, 62, 64], [55, 59, 62, 67])),
         melody=[(0, 0, 76, .72), (0, 2, 79, .58), (0, 4, 76, .64), (0, 5, 74, .52), (0, 6, 72, .70),
                 (1, 0, 72, .66), (1, 1, 69, .55), (1, 2, 72, .60), (1, 4, 76, .72), (1, 6, 72, .50),
                 (2, 0, 69, .66), (2, 1, 72, .55), (2, 2, 76, .68), (2, 4, 77, .64), (2, 6, 76, .56),
                 (3, 0, 74, .68), (3, 2, 76, .56), (3, 4, 79, .64), (3, 5, 76, .52), (3, 6, 74, .56), (3, 7, 72, .60)]),
    dict(name="Lantern", seed=202, bright=0.72, pad_amp=0.11, sub_amp=0.085, wet=0.38, cut=5400, arp=(0.28, 0.22, 0.26, 0.30, 0.22, 0.24, 0.20, 0.22),
         bars=bars((38, [50, 57, 62, 66], [62, 66, 69, 73]),
                   (35, [47, 54, 59, 62], [59, 62, 66, 69]),
                   (43, [55, 59, 62, 66], [59, 62, 66, 71]),
                   (45, [57, 62, 64, 67], [57, 62, 64, 67])),
         melody=[(0, 0, 78, .70), (0, 2, 81, .58), (0, 4, 78, .58), (0, 6, 76, .66),
                 (1, 0, 74, .70), (1, 1, 78, .55), (1, 2, 81, .64), (1, 4, 83, .70), (1, 6, 81, .52),
                 (2, 0, 79, .66), (2, 1, 78, .52), (2, 2, 74, .64), (2, 4, 71, .56), (2, 6, 74, .56),
                 (3, 0, 76, .66), (3, 2, 74, .52), (3, 4, 76, .60), (3, 5, 78, .56), (3, 6, 81, .70), (3, 7, 78, .48)]),
    dict(name="Harbor", seed=303, bright=0.70, pad_amp=0.12, sub_amp=0.09, wet=0.40, cut=5200, arp=(0.26, 0.24, 0.28, 0.22, 0.24, 0.28, 0.20, 0.22),
         bars=bars((41, [53, 60, 65, 69], [57, 60, 65, 69]),
                   (38, [50, 57, 62, 65], [57, 62, 65, 69]),
                   (34, [46, 53, 58, 62], [58, 62, 65, 69]),
                   (36, [48, 55, 60, 64], [60, 64, 67, 72])),
         melody=[(0, 0, 72, .70), (0, 2, 77, .66), (0, 4, 76, .56), (0, 5, 74, .52), (0, 6, 72, .66),
                 (1, 0, 74, .66), (1, 2, 77, .56), (1, 3, 79, .60), (1, 4, 81, .70), (1, 6, 79, .52),
                 (2, 0, 77, .66), (2, 1, 74, .52), (2, 2, 70, .66), (2, 4, 74, .60), (2, 6, 77, .60),
                 (3, 0, 79, .66), (3, 2, 76, .56), (3, 4, 72, .60), (3, 6, 74, .52), (3, 7, 76, .56)]),
    dict(name="Sundial", seed=404, bright=0.76, pad_amp=0.10, sub_amp=0.08, wet=0.34, cut=5800, arp=(0.30, 0.22, 0.26, 0.24, 0.28, 0.22, 0.26, 0.20),
         bars=bars((43, [55, 62, 67, 71], [59, 62, 67, 71]),
                   (40, [52, 59, 64, 67], [59, 64, 67, 71]),
                   (36, [48, 55, 60, 64], [55, 60, 64, 67]),
                   (38, [50, 57, 62, 66], [57, 62, 66, 69])),
         melody=[(0, 0, 79, .70), (0, 1, 78, .48), (0, 2, 79, .56), (0, 4, 83, .66), (0, 6, 81, .56), (0, 7, 79, .52),
                 (1, 0, 76, .66), (1, 2, 79, .56), (1, 4, 83, .66), (1, 6, 81, .52), (1, 7, 83, .56),
                 (2, 0, 84, .70), (2, 2, 79, .56), (2, 4, 76, .60), (2, 6, 79, .52),
                 (3, 0, 78, .66), (3, 1, 81, .52), (3, 2, 78, .56), (3, 4, 74, .66), (3, 6, 76, .56), (3, 7, 78, .52)]),
    dict(name="Snowfall", seed=505, bright=0.66, pad_amp=0.13, sub_amp=0.09, wet=0.44, cut=5000, arp=(0.24, 0.22, 0.26, 0.20, 0.24, 0.22, 0.20, 0.24),
         bars=bars((33, [45, 52, 60, 64], [57, 60, 64, 67]),
                   (41, [53, 60, 65, 69], [53, 57, 60, 64]),
                   (36, [48, 55, 60, 64], [60, 64, 67, 71]),
                   (43, [55, 62, 64, 67], [55, 59, 62, 64])),
         melody=[(0, 0, 76, .66), (0, 1, 74, .52), (0, 2, 72, .60), (0, 4, 69, .70), (0, 6, 72, .52),
                 (1, 0, 74, .60), (1, 2, 72, .52), (1, 3, 69, .56), (1, 4, 72, .60), (1, 6, 76, .66),
                 (2, 0, 79, .70), (2, 2, 76, .56), (2, 4, 72, .60), (2, 5, 74, .48), (2, 6, 76, .60),
                 (3, 0, 74, .66), (3, 2, 71, .52), (3, 4, 69, .66), (3, 6, 67, .52), (3, 7, 69, .52)]),
    dict(name="Cabin", seed=606, bright=0.72, pad_amp=0.115, sub_amp=0.085, wet=0.38, cut=5400, arp=(0.28, 0.24, 0.26, 0.22, 0.28, 0.22, 0.24, 0.20),
         bars=bars((40, [52, 59, 64, 67], [59, 62, 64, 67]),
                   (36, [48, 55, 60, 64], [55, 59, 60, 64]),
                   (43, [55, 62, 64, 67], [59, 62, 64, 67]),
                   (38, [50, 57, 62, 66], [54, 57, 62, 66])),
         melody=[(0, 0, 76, .66), (0, 2, 79, .56), (0, 4, 78, .52), (0, 5, 76, .56), (0, 6, 74, .62),
                 (1, 0, 72, .66), (1, 1, 74, .48), (1, 2, 76, .60), (1, 4, 72, .56), (1, 6, 71, .56),
                 (2, 0, 74, .62), (2, 2, 79, .66), (2, 4, 83, .70), (2, 6, 81, .52), (2, 7, 79, .52),
                 (3, 0, 78, .66), (3, 1, 81, .52), (3, 2, 78, .56), (3, 4, 74, .62), (3, 6, 76, .52), (3, 7, 74, .52)]),
    dict(name="Clouds", seed=707, bright=0.68, pad_amp=0.125, sub_amp=0.09, wet=0.42, cut=5100, arp=(0.26, 0.22, 0.28, 0.24, 0.22, 0.26, 0.20, 0.22),
         bars=bars((34, [46, 53, 58, 62], [58, 62, 65, 69]),
                   (31, [43, 50, 55, 58], [55, 58, 62, 65]),
                   (39, [51, 58, 63, 67], [58, 63, 67, 70]),
                   (41, [53, 60, 65, 69], [60, 65, 69, 72])),
         melody=[(0, 0, 77, .66), (0, 2, 74, .56), (0, 4, 70, .66), (0, 5, 72, .52), (0, 6, 74, .60),
                 (1, 0, 79, .66), (1, 2, 77, .52), (1, 3, 74, .56), (1, 4, 70, .60), (1, 6, 74, .52),
                 (2, 0, 75, .60), (2, 1, 77, .52), (2, 2, 79, .66), (2, 4, 82, .66), (2, 6, 79, .52),
                 (3, 0, 77, .60), (3, 2, 72, .56), (3, 4, 74, .52), (3, 5, 72, .52), (3, 6, 69, .60), (3, 7, 72, .52)]),
    dict(name="Glowstone", seed=808, bright=0.71, pad_amp=0.12, sub_amp=0.085, wet=0.40, cut=5300, arp=(0.27, 0.23, 0.25, 0.29, 0.21, 0.25, 0.22, 0.21),
         bars=bars((32, [44, 51, 56, 60], [56, 60, 63, 67]),
                   (29, [41, 48, 53, 56], [53, 56, 60, 63]),
                   (37, [49, 56, 61, 65], [56, 61, 65, 68]),
                   (39, [51, 58, 63, 67], [58, 63, 67, 70])),
         melody=[(0, 0, 75, .66), (0, 2, 72, .56), (0, 4, 68, .60), (0, 6, 72, .52), (0, 7, 75, .56),
                 (1, 0, 77, .66), (1, 2, 80, .60), (1, 4, 77, .52), (1, 5, 75, .52), (1, 6, 72, .60),
                 (2, 0, 73, .60), (2, 1, 75, .48), (2, 2, 77, .60), (2, 4, 80, .66), (2, 6, 77, .52),
                 (3, 0, 79, .66), (3, 2, 75, .56), (3, 4, 70, .60), (3, 5, 72, .52), (3, 6, 75, .60), (3, 7, 72, .48)]),
]


def make_track(spec):
    rng = np.random.default_rng(spec["seed"])
    piano_l = np.zeros((N, 2))
    pad_l = np.zeros((N, 2))
    low = np.zeros(N)

    for i, (bass, arp_notes, pad_notes) in enumerate(spec["bars"]):
        start = i * BAR
        # --- left hand: broken chord in 8th notes, gentle and even
        for s in range(8):
            note = arp_notes[(0, 1, 2, 3, 2, 1, 2, 3)[s] % len(arp_notes)]
            vel = spec["arp"][s]
            n = piano(note, vel, 2.6, spec["bright"], 1.3, rng)
            add(piano_l[:, 0], n[:, 0], start + s * STEP)
            add(piano_l[:, 1], n[:, 1], start + s * STEP)
        # --- right hand: the melody of this bar
        for (bar, step, note, vel) in spec["melody"]:
            if bar != i:
                continue
            t = start + step * STEP
            n = piano(note, vel, 3.4, spec["bright"], 2.0, rng)
            add(piano_l[:, 0], n[:, 0], t)
            add(piano_l[:, 1], n[:, 1], t)
        # --- warm pad swelling under the bar, and a soft sub on the bass
        for m in pad_notes:
            p = pad(hz(m), BAR + 1.4, rng, trem=0.35 if spec["pad_amp"] > 0.12 else 0.2)
            add(pad_l[:, 0], p[:, 0], start - 0.8)
            add(pad_l[:, 1], p[:, 1], start - 0.8)
        add(low, sub(hz(bass)), start)

    # --- stereo room: circular convolution with a soft synthesized impulse response
    ir = reverb_ir(rng)
    dry = piano_l.copy()
    wet = convolve_circular(dry, ir)
    piano_l = dry * 0.80 + wet * spec["wet"]

    # --- mix: piano in front, pad far behind, sub at the bottom; rounded top end
    pad_gain = spec["pad_amp"] / max(1.0, len(spec["bars"][0][2]) * 0.55)
    mix = piano_l + pad_l * pad_gain
    mix[:, 0] += low * spec["sub_amp"]
    mix[:, 1] += low * spec["sub_amp"] * 0.92
    mix = lowpass_circular(mix, spec["cut"], order=4)
    mix -= mix.mean(axis=0, keepdims=True)
    peak = np.max(np.abs(mix))
    if peak > 0:
        mix = mix / peak * 0.50
    # a touch of soft saturation: rounds the peaks, never clips
    mix = np.tanh(mix * 1.1) / 1.1
    return mix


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
    for i, spec in enumerate(TRACKS, 1):
        mix = make_track(spec)
        path = os.path.join(OUT, "hover_%d.wav" % i)
        write_wav(path, mix)
        size = os.path.getsize(path)
        total += size
        jump = float(np.max(np.abs(mix[0] - mix[-1])))
        typ = float(np.percentile(np.abs(np.diff(mix, axis=0)), 95))
        print("%d %-10s %6.1f KB  seam-jump %.4f (p95 step %.4f)  peak %.2f  rms %.3f" % (
            i, spec["name"], size / 1024.0, jump, typ, float(np.max(np.abs(mix))), float(np.sqrt(np.mean(mix ** 2)))))
    print("total %.2f MB" % (total / 1048576.0))


if __name__ == "__main__":
    main()
