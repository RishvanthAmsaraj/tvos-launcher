# Synthesises TV OS's interface sounds into app\src\main\res\raw (16-bit WAV, 48 kHz).
# Original sounds in a modern games-console style (not any console's actual audio), pitched low and warm: soft felt
# taps around A3-B4 with a warm body and a soft sub-bass thump under them (weight on a soundbar), a glint of glass
# on top, an airy rising swell for panels, and long chords over a deep pad for power on and off. Everything is
# low-passed (3.4-4.2 kHz for the taps) and gently attacked.
param([string]$Out = (Join-Path $PSScriptRoot '..\app\src\main\res\raw'))
New-Item -ItemType Directory -Force $Out | Out-Null

Add-Type -TypeDefinition @'
using System;
using System.IO;

public static class TvOsSynth {
    const int SR = 48000;

    static double[] Buf(double seconds) { return new double[(int)(seconds * SR)]; }

    // One note: partials at the given ratios (inharmonic ratios give a glassy tone) with their own amplitudes, a
    // raised-cosine attack, an exponential decay in which partial h decays (1 + 0.9 h) times faster, an optional
    // pitch settle (bend cents over bendTau) and a pan for stereo buffers.
    static void Note(double[] l, double[] r, double start, double f, double amp, double attack, double tau,
                     double[] ratio, double[] harm, double bend, double bendTau, double pan) {
        int i0 = (int)(start * SR);
        var ph = new double[harm.Length];
        double gl = Math.Cos((pan + 1) * Math.PI / 4), gr = Math.Sin((pan + 1) * Math.PI / 4);
        for (int i = i0; i < l.Length; i++) {
            double t = (i - i0) / (double)SR;
            double att = t < attack ? 0.5 - 0.5 * Math.Cos(Math.PI * t / attack) : 1.0;
            double dec = Math.Exp(-Math.Max(0, t - attack) / tau);
            if (t > attack && dec < 1e-5) break;
            double cents = bendTau > 0 ? bend * Math.Exp(-t / bendTau) : 0;
            double ff = f * Math.Pow(2, cents / 1200.0);
            double s = 0;
            for (int h = 0; h < harm.Length; h++) {
                double fh = ff * ratio[h];
                if (fh > SR * 0.45) continue;
                ph[h] += 2 * Math.PI * fh / SR;
                s += harm[h] * Math.Sin(ph[h]) * Math.Pow(dec, 1 + 0.9 * h);
            }
            double v = amp * att * s;
            if (r == null) { l[i] += v; } else { l[i] += v * gl; r[i] += v * gr; }
        }
    }

    static readonly double[] Glass = { 1.0, 2.0, 2.76, 5.40 };      // a struck glass: fundamental, octave, two bright partials
    static readonly double[] GlassAmp = { 1.0, 0.30, 0.16, 0.05 };
    static readonly double[] Pad = { 1.0, 2.0, 3.0 };
    static readonly double[] PadAmp = { 1.0, 0.25, 0.08 };
    static readonly double[] Felt = { 1.0, 2.0, 3.01 };              // a felt-tipped mallet: round, few bright partials
    static readonly double[] FeltAmp = { 1.0, 0.18, 0.05 };
    static readonly double[] Sub = { 1.0 };                           // a pure sine, for the thump under a tap
    static readonly double[] SubAmp = { 1.0 };

    class Biquad {
        double b0, b1, b2, a1, a2, x1, x2, y1, y2;
        public void LowPass(double f, double q) {
            double w = 2 * Math.PI * Math.Min(f, SR * 0.45) / SR, al = Math.Sin(w) / (2 * q), c = Math.Cos(w), a0 = 1 + al;
            b0 = (1 - c) / 2 / a0; b1 = (1 - c) / a0; b2 = b0; a1 = -2 * c / a0; a2 = (1 - al) / a0;
        }
        public void BandPass(double f, double q) {
            double w = 2 * Math.PI * Math.Min(f, SR * 0.45) / SR, al = Math.Sin(w) / (2 * q), c = Math.Cos(w), a0 = 1 + al;
            b0 = al / a0; b1 = 0; b2 = -al / a0; a1 = -2 * c / a0; a2 = (1 - al) / a0;
        }
        public double Run(double x) {
            double y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x; y2 = y1; y1 = y;
            return y;
        }
    }

    // Band-passed noise ("air") with an envelope; its centre can sweep from f0 to f1.
    static void Air(double[] b, double start, double dur, double amp, double f0, double f1, double q,
                    double attack, double tau, int seed) {
        var rnd = new Random(seed);
        var bp = new Biquad();
        int i0 = (int)(start * SR), n = (int)(dur * SR);
        for (int k = 0; k < n && i0 + k < b.Length; k++) {
            double t = k / (double)SR;
            if ((k & 15) == 0) bp.BandPass(f0 * Math.Pow(f1 / f0, Math.Min(1, t / dur)), q);
            double env = (t < attack ? 0.5 - 0.5 * Math.Cos(Math.PI * t / attack) : 1.0) * Math.Exp(-Math.Max(0, t - attack) / tau);
            b[i0 + k] += amp * env * bp.Run(rnd.NextDouble() * 2 - 1);
        }
    }

    static void LowPass(double[] b, Func<double, double> cutoff, double q) {
        var f = new Biquad();
        for (int i = 0; i < b.Length; i++) {
            if ((i & 15) == 0) f.LowPass(cutoff(i / (double)SR), q);
            b[i] = f.Run(b[i]);
        }
    }

    // A small Schroeder hall (6 damped combs into 2 all-passes); the right channel's delays are offset for width.
    static double[] Hall(double[] dry, double room, double damp, int spread) {
        int[] combs = { 1214, 1293, 1390, 1476, 1548, 1623 };
        int[] alls = { 605, 480 };
        var wet = new double[dry.Length];
        foreach (int c0 in combs) {
            int d = c0 + spread; var line = new double[d]; int p = 0; double lp = 0;
            for (int i = 0; i < dry.Length; i++) {
                double o = line[p];
                lp = o * (1 - damp) + lp * damp;
                line[p] = dry[i] * 0.015 + lp * room;
                p = (p + 1) % d;
                wet[i] += o;
            }
        }
        foreach (int a0 in alls) {
            int d = a0 + spread; var line = new double[d]; int p = 0;
            for (int i = 0; i < wet.Length; i++) {
                double bo = line[p], x = wet[i];
                line[p] = x + bo * 0.5;
                wet[i] = bo - x;
                p = (p + 1) % d;
            }
        }
        return wet;
    }

    static void Mix(double[] dst, double[] src, double k) { for (int i = 0; i < dst.Length; i++) dst[i] += src[i] * k; }

    static void FadeOut(double[] b, double seconds) {
        int n = (int)(seconds * SR);
        for (int i = 0; i < n && i < b.Length; i++) {
            double x = i / (double)n;
            b[b.Length - 1 - i] *= 0.5 - 0.5 * Math.Cos(Math.PI * x);
        }
    }

    static void Save(string path, double[] l, double[] r, double peak) {
        double m = 1e-9;
        foreach (var v in l) m = Math.Max(m, Math.Abs(v));
        if (r != null) foreach (var v in r) m = Math.Max(m, Math.Abs(v));
        double k = peak / m;
        short ch = (short)(r == null ? 1 : 2);
        using (var f = new BinaryWriter(File.Create(path))) {
            int dataLen = l.Length * 2 * ch;
            f.Write(new char[] { 'R', 'I', 'F', 'F' }); f.Write(36 + dataLen); f.Write(new char[] { 'W', 'A', 'V', 'E' });
            f.Write(new char[] { 'f', 'm', 't', ' ' }); f.Write(16); f.Write((short)1); f.Write(ch);
            f.Write(SR); f.Write(SR * 2 * ch); f.Write((short)(2 * ch)); f.Write((short)16);
            f.Write(new char[] { 'd', 'a', 't', 'a' }); f.Write(dataLen);
            for (int i = 0; i < l.Length; i++) {
                f.Write((short)Math.Round(Math.Max(-1, Math.Min(1, l[i] * k)) * 32767));
                if (r != null) f.Write((short)Math.Round(Math.Max(-1, Math.Min(1, r[i] * k)) * 32767));
            }
        }
    }

    // A mono UI sound with a little room around it.
    static void Room(double[] b, double wet) { Mix(b, Hall(b, 0.74, 0.40, 0), wet); }

    public static void Make(string dir) {
        // focus moved: a soft felt tap (A4) on a warm A3, a sub-bass thump (A2, settling from a little above) and a
        // glint of glass on top
        var tick = Buf(0.20);
        Note(tick, null, 0, 440.00, 0.85, 0.0030, 0.026, Felt, FeltAmp, 20, 0.006, 0);
        Note(tick, null, 0, 440.00, 0.10, 0.0020, 0.016, Glass, GlassAmp, 0, 0, 0);
        Note(tick, null, 0, 220.00, 0.45, 0.0035, 0.034, Pad, PadAmp, 0, 0, 0);
        Note(tick, null, 0, 110.00, 0.55, 0.0020, 0.030, Sub, SubAmp, 300, 0.012, 0);
        Air(tick, 0, 0.010, 0.04, 1600, 1300, 1.3, 0.001, 0.004, 1);
        LowPass(tick, t => 3600, 0.7);
        Room(tick, 0.20);
        FadeOut(tick, 0.05);
        Save(Path.Combine(dir, "tick.wav"), tick, null, 0.62);

        // OK: two felt notes a fifth apart (E4, B4) over a warm E3 and a deep thump (E2), the upper a moment later
        // with its glint, ringing longer
        var sel = Buf(0.52);
        Note(sel, null, 0.000, 329.63, 0.85, 0.0030, 0.085, Felt, FeltAmp, 0, 0, 0);
        Note(sel, null, 0.035, 493.88, 0.70, 0.0030, 0.105, Felt, FeltAmp, 0, 0, 0);
        Note(sel, null, 0.035, 493.88, 0.10, 0.0025, 0.060, Glass, GlassAmp, 0, 0, 0);
        Note(sel, null, 0.000, 164.81, 0.45, 0.0060, 0.120, Pad, PadAmp, 0, 0, 0);
        Note(sel, null, 0.000, 82.41, 0.55, 0.0025, 0.050, Sub, SubAmp, 300, 0.014, 0);
        Air(sel, 0, 0.02, 0.04, 1500, 1200, 1.2, 0.001, 0.006, 2);
        LowPass(sel, t => 4200, 0.7);
        Room(sel, 0.28);
        FadeOut(sel, 0.09);
        Save(Path.Combine(dir, "select.wav"), sel, null, 0.64);

        // Back: the same felt stepping down a fourth (F#4 to C#4) over C#3 and a soft thump, quieter
        var back = Buf(0.46);
        Note(back, null, 0.000, 369.99, 0.70, 0.0040, 0.065, Felt, FeltAmp, 0, 0, 0);
        Note(back, null, 0.040, 277.18, 0.80, 0.0040, 0.095, Felt, FeltAmp, 0, 0, 0);
        Note(back, null, 0.040, 138.59, 0.40, 0.0070, 0.110, Pad, PadAmp, 0, 0, 0);
        Note(back, null, 0.040, 69.30, 0.45, 0.0025, 0.045, Sub, SubAmp, 250, 0.014, 0);
        LowPass(back, t => 3400, 0.7);
        Room(back, 0.24);
        FadeOut(back, 0.09);
        Save(Path.Combine(dir, "back.wav"), back, null, 0.58);

        // a panel opening: a rising swell of air under a soft open chord (B3 F#4 C#5 over B2) that blooms in
        var menu = Buf(0.85);
        Air(menu, 0, 0.34, 0.38, 380, 1300, 1.6, 0.10, 0.11, 3);
        Note(menu, null, 0.04, 246.94, 0.42, 0.060, 0.26, Felt, FeltAmp, 0, 0, 0);
        Note(menu, null, 0.07, 369.99, 0.34, 0.060, 0.28, Felt, FeltAmp, 0, 0, 0);
        Note(menu, null, 0.10, 554.37, 0.18, 0.070, 0.28, Glass, GlassAmp, 0, 0, 0);
        Note(menu, null, 0.04, 123.47, 0.32, 0.070, 0.32, Pad, PadAmp, 0, 0, 0);
        LowPass(menu, t => 4200, 0.7);
        Room(menu, 0.32);
        FadeOut(menu, 0.16);
        Save(Path.Combine(dir, "menu.wav"), menu, null, 0.52);

        // power on: a deep pad swells up and a crystalline arpeggio rises out of it (C4 to G5) into a wide chord
        {
            double len = 4.4;
            var l = Buf(len); var r = Buf(len);
            double[] pad = { 65.41, 98.00, 130.81, 196.00 };
            for (int i = 0; i < pad.Length; i++) {
                Note(l, r, 0.0, pad[i] * Math.Pow(2, 4 / 1200.0), 0.34 - 0.05 * i, 0.9, 2.4, Pad, PadAmp, 0, 0, -0.2 + 0.13 * i);
                Note(l, r, 0.01, pad[i] * Math.Pow(2, -4 / 1200.0), 0.34 - 0.05 * i, 1.0, 2.4, Pad, PadAmp, 0, 0, 0.2 - 0.13 * i);
            }
            double[] arp = { 261.63, 329.63, 392.00, 493.88, 587.33, 783.99 };
            double[] pan = { -0.35, 0.30, -0.20, 0.40, -0.10, 0.20 };
            for (int i = 0; i < arp.Length; i++)
                Note(l, r, 0.55 + 0.12 * i, arp[i], 0.44 - 0.04 * i, 0.008, 1.6, Glass, GlassAmp, 0, 0, pan[i]);
            Air(l, 0.3, 1.6, 0.07, 1400, 4200, 1.2, 0.8, 0.6, 7);
            Air(r, 0.3, 1.6, 0.07, 1500, 4400, 1.2, 0.8, 0.6, 8);
            LowPass(l, t => 6000, 0.7); LowPass(r, t => 6000, 0.7);
            var hl = Hall(l, 0.88, 0.32, 0); var hr = Hall(r, 0.88, 0.32, 23);
            Mix(l, hl, 0.34); Mix(r, hr, 0.34);
            FadeOut(l, 0.7); FadeOut(r, 0.7);
            Save(Path.Combine(dir, "hello.wav"), l, r, 0.8);
        }

        // goodbye: the same colours in reverse, a falling arpeggio (G5 to C4) settling onto a deep chord that fades
        {
            double len = 3.8;
            var l = Buf(len); var r = Buf(len);
            double[] arp = { 783.99, 587.33, 493.88, 392.00, 329.63, 261.63 };
            double[] pan = { 0.20, -0.10, 0.40, -0.20, 0.30, -0.35 };
            for (int i = 0; i < arp.Length; i++)
                Note(l, r, 0.11 * i, arp[i], 0.24 + 0.03 * i, 0.008, 1.1, Glass, GlassAmp, 0, 0, pan[i]);
            double[] pad = { 65.41, 98.00, 130.81, 196.00 };
            for (int i = 0; i < pad.Length; i++) {
                Note(l, r, 0.45, pad[i] * Math.Pow(2, 4 / 1200.0), 0.32 - 0.05 * i, 0.6, 1.5, Pad, PadAmp, 0, 0, -0.2 + 0.13 * i);
                Note(l, r, 0.46, pad[i] * Math.Pow(2, -4 / 1200.0), 0.32 - 0.05 * i, 0.7, 1.5, Pad, PadAmp, 0, 0, 0.2 - 0.13 * i);
            }
            Func<double, double> close = t => 6000 * Math.Pow(400 / 6000.0, Math.Min(1, t / 3.4));
            LowPass(l, close, 0.7); LowPass(r, close, 0.7);
            var hl = Hall(l, 0.88, 0.32, 0); var hr = Hall(r, 0.88, 0.32, 23);
            Mix(l, hl, 0.34); Mix(r, hr, 0.34);
            FadeOut(l, 0.8); FadeOut(r, 0.8);
            Save(Path.Combine(dir, "goodbye.wav"), l, r, 0.8);
        }
    }
}
'@

[TvOsSynth]::Make((Resolve-Path $Out).Path)
Get-ChildItem $Out -Filter *.wav | Select-Object Name, Length
