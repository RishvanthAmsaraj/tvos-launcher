package dev.tvos.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The live background ("Tide"): fine lines of light twisting into slow ribbons, with motes of light drifting
 * around them, over deep blue. Original artwork, in the spirit of a games console's living menu backdrop.
 *
 * It is not drawn by the UI at all. On first run TV OS renders one seamless 20 s loop with OpenGL straight into
 * the TV's hardware video encoder, and from then on plays it with the hardware video decoder on a surface behind
 * the window. Video goes to the display's own video plane, so a moving background costs the GPU nothing, and the
 * UI above it only redraws when it changes (this box's GPU can't afford to repaint a full screen every frame).
 */
object Live {
    const val VERSION = 1
    const val LOOP_S = 20
    const val FPS = 30
    const val W = 1920
    const val H = 1080

    fun dir(c: Context) = File(c.getExternalFilesDir(null) ?: c.filesDir, "live").apply { mkdirs() }
    fun loopVideo(c: Context) = File(dir(c), "tide-v$VERSION.mp4")
    fun still(c: Context) = File(dir(c), "tide-v$VERSION.jpg")

    /**
     * A photo put on the TV as the background instead (background.jpg in TV OS's files folder, beside the profile
     * photo; copied there by the setup script, never part of the app), with no sky over it. It is shown the way the
     * loop is: TV OS turns it once into a one-frame video ([photoVideo]) that plays on the display's video plane, so
     * the GPU never paints it. (Drawn by the GPU, a photo behind the dock cost a small box's GPU 11 ms a frame.)
     */
    fun photo(c: Context) = File(c.getExternalFilesDir(null) ?: c.filesDir, "background.jpg")

    fun hasPhoto(c: Context) = photo(c).length() > 0

    /** The photo as video, named after the photo's size and date, so a new photo makes a new one. */
    fun photoVideo(c: Context): File {
        val p = photo(c)
        return File(dir(c), "photo-${p.length()}-${p.lastModified()}.mp4")
    }

    /** What plays behind Home: the photo's video when there is a photo, otherwise the loop. */
    fun video(c: Context) = if (hasPhoto(c)) photoVideo(c) else loopVideo(c)

    fun ready(c: Context) = if (hasPhoto(c)) photoVideo(c).length() > 0 else loopVideo(c).length() > 0 && still(c).length() > 0

    /** The background photo at about the screen's size (a halved copy of a much bigger photo), on the GPU only. */
    fun decodePhoto(c: Context): Bitmap? {
        val f = photo(c)
        if (f.length() <= 0) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            val dm = c.resources.displayMetrics
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= dm.widthPixels && bounds.outHeight / (sample * 2) >= dm.heightPixels) sample *= 2
            BitmapFactory.decodeFile(f.path, gpuOnly().apply { inSampleSize = sample })
        } catch (e: Exception) {
            null
        }
    }

    private var making = false

    /**
     * Make what plays if it isn't there yet: the loop (a few minutes, once; [onStill] once its first frame exists, a
     * stand-in while the rest renders) or, with a background photo, the photo's video (a second). [onVideo] when it
     * is ready to play. Both on the main thread.
     */
    fun ensure(c: Context, onStill: () -> Unit, onVideo: () -> Unit) {
        val photo = hasPhoto(c)
        if (ready(c)) { if (!photo) onStill(); onVideo(); return }
        if (making) return
        making = true
        val app = c.applicationContext
        val main = Handler(Looper.getMainLooper())
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val ok = try {
                if (photo) PhotoRenderer(app).render(photoVideo(app)) else TideRenderer(app).render { main.post(onStill) }
            } catch (e: Throwable) {
                false
            }
            main.post {
                making = false
                tidy(app)
                if (ok) onVideo()
            }
        }, "tvos-live-make").start()
    }

    /** Remove loops left by older versions of the artwork, and videos of earlier photos. */
    fun tidy(c: Context) {
        val keep = if (hasPhoto(c)) photoVideo(c).name else ""
        dir(c).listFiles()?.forEach { f ->
            val old = if (f.name.startsWith("photo-")) f.name != keep else !f.name.contains("-v$VERSION.")
            if (old && !f.name.endsWith(".tmp")) f.delete()
        }
    }
}

/** The artwork: one fragment shader, periodic in time so frame 600 flows straight back into frame 0. */
private const val TIDE_FS = """
precision highp float;
uniform vec2 uRes;
uniform float uTime;
uniform float uLoop;

float sm(float a, float b, float x) { float t = clamp((x - a) / (b - a), 0.0, 1.0); return t * t * (3.0 - 2.0 * t); }
float h2(vec2 c, float k) { return fract(sin(c.x * 127.1 + c.y * 311.7 + k * 74.7) * 43758.5453); }

void main() {
    float u = gl_FragCoord.x / uRes.x;
    float v = 1.0 - gl_FragCoord.y / uRes.y;
    float aspect = uRes.x / uRes.y;
    float px = 1.0 / uRes.y;
    float ph = 6.2831853 * uTime / uLoop;
    float PI = 3.14159265;

    // deep blue, lighter through the middle, two soft blooms
    vec3 col = mix(vec3(0.008, 0.030, 0.095), vec3(0.020, 0.105, 0.290), sm(0.0, 0.62, v));
    col = mix(col, vec3(0.004, 0.022, 0.070), sm(0.62, 1.0, v));
    vec2 d = vec2((u - 0.70) * aspect, v - 0.44);
    col += vec3(0.040, 0.110, 0.260) * exp(-dot(d, d) * 2.6);
    d = vec2((u - 0.18) * aspect, v - 0.30);
    col += vec3(0.030, 0.040, 0.120) * exp(-dot(d, d) * 3.0);

    // sheet A: sixteen fine lines twisting into a silky ribbon, a faint veil of light between them
    float sheetA = 0.0;
    float lo = 10.0;
    float hi = -10.0;
    for (int j = 0; j < 16; j++) {
        float jf = float(j);
        float s = jf - 7.5;
        float y = 0.500 + 0.075 * sin(2.1 * u * PI + ph + 0.10 * jf)
                + 0.030 * sin(4.7 * u * PI - 2.0 * ph + 0.9 + 0.07 * jf)
                + 0.0052 * s * (1.0 + 0.85 * sin(1.4 * u * PI + ph + 1.7));
        float dy = v - y;
        float line = exp(-pow(dy / (1.25 * px), 2.0)) + 0.22 * exp(-pow(dy / (5.5 * px), 2.0));
        sheetA += line * (0.30 + 0.70 * sin(PI * (jf + 0.5) / 16.0));
        lo = min(lo, y);
        hi = max(hi, y);
    }
    col += vec3(0.60, 0.86, 1.00) * 0.26 * sheetA;
    float inside = sm(-2.0 * px, 6.0 * px, v - lo) * sm(-2.0 * px, 6.0 * px, hi - v);
    col += vec3(0.10, 0.26, 0.55) * 0.36 * inside;

    // sheet B: wider and dimmer, moving the other way
    float sheetB = 0.0;
    for (int j = 0; j < 10; j++) {
        float jf = float(j);
        float s = jf - 4.5;
        float y = 0.615 + 0.090 * sin(1.5 * u * PI - ph + 2.4 + 0.12 * jf)
                + 0.028 * sin(3.6 * u * PI + 2.0 * ph + 0.4)
                + 0.0085 * s * (1.0 + 0.7 * sin(1.1 * u * PI - ph));
        float dy = v - y;
        float line = exp(-pow(dy / (1.4 * px), 2.0)) + 0.25 * exp(-pow(dy / (7.0 * px), 2.0));
        sheetB += line * (0.25 + 0.75 * sin(PI * (jf + 0.5) / 10.0));
    }
    col += vec3(0.32, 0.55, 1.00) * 0.11 * sheetB;

    // motes of light: at most one per cell, circling slowly and twinkling, densest around the waves
    vec2 g = vec2(30.0, 17.0);
    vec2 cp = vec2(u, v) * g;
    vec2 ci = floor(cp);
    float motes = 0.0;
    for (int oi = -1; oi <= 1; oi++) {
        for (int oj = -1; oj <= 1; oj++) {
            vec2 c = ci + vec2(float(oi), float(oj));
            float band = exp(-pow((c.y / g.y - 0.54) / 0.26, 2.0));
            if (h2(c, 1.0) < 0.18 + 0.45 * band) {
                float r = 0.30 * h2(c, 2.0);
                float a0 = 6.2832 * h2(c, 3.0);
                float k = floor(1.0 + 2.0 * h2(c, 4.0));
                vec2 m = c + 0.5 + 0.35 * (vec2(h2(c, 5.0), h2(c, 6.0)) - 0.5) + r * vec2(cos(k * ph + a0), sin(k * ph + a0));
                vec2 dd = (cp - m) / g * vec2(aspect, 1.0);
                float dist = length(dd) / px;
                float size = 0.8 + 1.4 * h2(c, 7.0);
                float tw = 0.45 + 0.55 * (0.5 + 0.5 * sin(floor(1.0 + 3.0 * h2(c, 8.0)) * ph + 6.2832 * h2(c, 9.0)));
                float glow = exp(-pow(dist / size, 2.0)) + 0.18 * exp(-pow(dist / (size * 5.0), 2.0));
                motes += glow * tw * (0.35 + 0.65 * h2(c, 10.0));
            }
        }
    }
    col += vec3(0.70, 0.88, 1.00) * 0.55 * motes;

    // vignette, a gentle tone curve, and dither so the video encoder sees no flat bands
    vec2 r = vec2((u - 0.5) * 1.15, (v - 0.52) * 1.25);
    col *= 1.0 - 0.55 * dot(r, r);
    col = 1.0 - exp(-col * 1.15);
    float n = fract(sin(dot(gl_FragCoord.xy + uTime * 61.0, vec2(12.9898, 78.233))) * 43758.5453);
    col += (n - 0.5) / 255.0;
    gl_FragColor = vec4(col, 1.0);
}
"""

private const val QUAD_VS = """
attribute vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""

/** Renders the loop with OpenGL ES 2 into the hardware encoder (HEVC, else H.264) and saves frame 0 as a still. */
private class TideRenderer(private val c: Context) {
    fun render(onStill: () -> Unit): Boolean {
        val frames = Live.LOOP_S * Live.FPS
        val hevc = hasEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC)
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val fmt = MediaFormat.createVideoFormat(mime, Live.W, Live.H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, if (hevc) 12_000_000 else 16_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, Live.FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        val codec = MediaCodec.createEncoderByType(mime)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = codec.createInputSurface()
        codec.start()
        val tmp = File(Live.dir(c), "tide-v${Live.VERSION}.mp4.tmp")
        val muxer = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val egl = Egl(input)
        var track = -1
        var written = 0
        val info = MediaCodec.BufferInfo()

        fun drain(end: Boolean) {
            while (true) {
                val i = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                when {
                    i == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    }
                    i >= 0 -> {
                        val buf = codec.getOutputBuffer(i)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                            written++
                        }
                        codec.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        try {
            val prog = egl.program(QUAD_VS, TIDE_FS)
            val uRes = GLES20.glGetUniformLocation(prog, "uRes")
            val uTime = GLES20.glGetUniformLocation(prog, "uTime")
            val uLoop = GLES20.glGetUniformLocation(prog, "uLoop")
            GLES20.glUniform2f(uRes, Live.W.toFloat(), Live.H.toFloat())
            GLES20.glUniform1f(uLoop, Live.LOOP_S.toFloat())
            GLES20.glViewport(0, 0, Live.W, Live.H)
            for (f in 0 until frames) {
                GLES20.glUniform1f(uTime, f.toFloat() / Live.FPS)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                if (f == 0) {
                    saveStill(egl.read(Live.W, Live.H))
                    onStill()
                }
                EGLExt.eglPresentationTimeANDROID(egl.display, egl.surface, f * 1_000_000_000L / Live.FPS)
                EGL14.eglSwapBuffers(egl.display, egl.surface)
                drain(false)
                // leave the GPU room for the UI while this renders in the background
                Thread.sleep(12)
            }
            codec.signalEndOfInputStream()
            drain(true)
        } finally {
            egl.release()
            try { codec.stop() } catch (e: Exception) {}
            codec.release()
            try { muxer.stop() } catch (e: Exception) {}
            muxer.release()
            input.release()
        }
        if (written < frames * 9 / 10) { tmp.delete(); return false }
        Live.loopVideo(c).delete()
        return tmp.renameTo(Live.loopVideo(c))
    }

    private fun saveStill(b: Bitmap) {
        // GL rows come bottom-up
        val flipped = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { preScale(1f, -1f) }, false)
        b.recycle()
        val tmp = File(Live.dir(c), "tide-v${Live.VERSION}.jpg.tmp")
        FileOutputStream(tmp).use { flipped.compress(Bitmap.CompressFormat.JPEG, 94, it) }
        flipped.recycle()
        Live.still(c).delete()
        tmp.renameTo(Live.still(c))
    }

    private fun hasEncoder(mime: String) = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
        info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } &&
            (Build.VERSION.SDK_INT < 29 || info.isHardwareAccelerated)
    }
}

private const val PHOTO_VS = """
attribute vec2 aPos;
uniform vec2 uScale;
uniform vec2 uOffset;
varying vec2 vUv;
void main() {
    // screen top-left is the photo's first row; the scale and offset crop it to fill the screen
    vUv = vec2(aPos.x * 0.5 + 0.5, 0.5 - aPos.y * 0.5) * uScale + uOffset;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

private const val PHOTO_FS = """
precision mediump float;
uniform sampler2D uTex;
varying vec2 vUv;
void main() { gl_FragColor = texture2D(uTex, vUv); }
"""

/**
 * The background photo as a short video (two identical frames, HEVC else H.264, a generous bitrate so the paper
 * and faces stay crisp), drawn with OpenGL into the hardware encoder like the loop: cropped to fill the screen.
 */
private class PhotoRenderer(private val c: Context) {
    fun render(out: File): Boolean {
        val bmp = BitmapFactory.decodeFile(Live.photo(c).path) ?: return false
        val hevc = hasEncoder(MediaFormat.MIMETYPE_VIDEO_HEVC)
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val fmt = MediaFormat.createVideoFormat(mime, Live.W, Live.H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 30_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 5)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        val codec = MediaCodec.createEncoderByType(mime)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = codec.createInputSurface()
        codec.start()
        val tmp = File(out.path + ".tmp")
        val muxer = MediaMuxer(tmp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val egl = Egl(input)
        var track = -1
        var written = 0
        val info = MediaCodec.BufferInfo()

        fun drain(end: Boolean) {
            while (true) {
                val i = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                when {
                    i == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    }
                    i >= 0 -> {
                        val buf = codec.getOutputBuffer(i)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                            written++
                        }
                        codec.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        try {
            val prog = egl.program(PHOTO_VS, PHOTO_FS)
            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            // crop to fill: the part of the photo with the screen's shape, centred
            val screen = Live.W.toFloat() / Live.H
            val pic = bmp.width.toFloat() / bmp.height
            val sx = if (pic > screen) screen / pic else 1f
            val sy = if (pic > screen) 1f else pic / screen
            bmp.recycle()
            GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uScale"), sx, sy)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uOffset"), (1f - sx) / 2f, (1f - sy) / 2f)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0)
            GLES20.glViewport(0, 0, Live.W, Live.H)
            for (f in 0 until 2) {
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                EGLExt.eglPresentationTimeANDROID(egl.display, egl.surface, f * 200_000_000L)
                EGL14.eglSwapBuffers(egl.display, egl.surface)
                drain(false)
            }
            codec.signalEndOfInputStream()
            drain(true)
        } finally {
            egl.release()
            try { codec.stop() } catch (e: Exception) {}
            codec.release()
            try { muxer.stop() } catch (e: Exception) {}
            muxer.release()
            input.release()
        }
        if (written < 1) { tmp.delete(); return false }
        out.delete()
        return tmp.renameTo(out)
    }

    private fun hasEncoder(mime: String) = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
        info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } &&
            (Build.VERSION.SDK_INT < 29 || info.isHardwareAccelerated)
    }
}

/** A minimal EGL context drawing into a [Surface] (the encoder's input), with one full-screen quad. */
private class Egl(target: Surface) {
    val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    val context: android.opengl.EGLContext
    val surface: android.opengl.EGLSurface

    init {
        val v = IntArray(2)
        EGL14.eglInitialize(display, v, 0, v, 1)
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, 0x3142 /* EGL_RECORDABLE_ANDROID */, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, n, 0)
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        surface = EGL14.eglCreateWindowSurface(display, configs[0], target, intArrayOf(EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, surface, surface, context)
    }

    fun program(vs: String, fs: String): Int {
        fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also { s ->
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES20.glGetShaderInfoLog(s) }
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glBindAttribLocation(p, 0, "aPos")
        GLES20.glLinkProgram(p)
        GLES20.glUseProgram(p)
        val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).apply { position(0) }
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
        return p
    }

    fun read(w: Int, h: Int): Bitmap {
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(buf) }
    }

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
    }
}

/**
 * Plays the loop on a surface with the hardware decoder, forever and without a seam: when the file ends the
 * reader jumps back to its start and the timestamps simply carry on, so the decoder never stops or flushes.
 */
class LivePlayer(private val file: File, private val surface: Surface, private val onFirstFrame: (LivePlayer) -> Unit) {
    @Volatile private var running = false
    private var thread: Thread? = null

    /** How long the decoder took to get going, for the log (filled in before [onFirstFrame]). */
    @Volatile var startup = ""
        private set

    fun start() {
        if (running) return
        running = true
        thread = Thread({ play() }, "tvos-live").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(800)
        thread = null
    }

    private fun play() {
        val t0 = SystemClock.uptimeMillis()
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(file.path)
            val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val loopUs = Live.LOOP_S * 1_000_000L
            val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            val made = SystemClock.uptimeMillis() - t0
            codec = c
            var told = false
            var ready = 0L
            fun tell() {
                told = true
                startup = "decoder made in $made ms, running in $ready ms, frame shown ${SystemClock.uptimeMillis() - t0} ms after start"
                Handler(Looper.getMainLooper()).post { onFirstFrame(this) }
            }
            if (Build.VERSION.SDK_INT >= 23) {
                c.setOnFrameRenderedListener({ _, _, _ -> if (!told) tell() }, Handler(Looper.getMainLooper()))
            }
            c.configure(fmt, surface, null, 0)
            c.start()
            ready = SystemClock.uptimeMillis() - t0
            val info = MediaCodec.BufferInfo()
            var offsetUs = 0L
            var startNs = -1L
            while (running) {
                // every free input buffer at once (the decoder takes several before its first picture, and Home's
                // still waits on that), waiting a moment only for the first
                for (n in 0 until FEED_MAX) {
                    val inIdx = c.dequeueInputBuffer(if (n == 0) 4000L else 0L)
                    if (inIdx < 0) break
                    val buf = c.getInputBuffer(inIdx)!!
                    var size = ex.readSampleData(buf, 0)
                    if (size < 0) {
                        // the end of the loop: start reading it again, a loop's length later
                        offsetUs += loopUs
                        ex.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        size = ex.readSampleData(buf, 0)
                    }
                    c.queueInputBuffer(inIdx, 0, maxOf(size, 0), ex.sampleTime + offsetUs, 0)
                    ex.advance()
                }
                val outIdx = c.dequeueOutputBuffer(info, 4000)
                if (outIdx >= 0) {
                    // the first picture goes up straight away; the rest keep time from it
                    if (startNs < 0) startNs = System.nanoTime() + 12_000_000L - info.presentationTimeUs * 1000
                    val at = startNs + info.presentationTimeUs * 1000
                    // hand each frame over shortly before it is due, so the decoder never runs far ahead (in short
                    // naps: a photo's frames are 20 s apart, and stop() mustn't wait that long)
                    var early = at - System.nanoTime() - 25_000_000L
                    while (early > 0 && running) {
                        val nap = minOf(early, 100_000_000L)
                        Thread.sleep(nap / 1_000_000, (nap % 1_000_000).toInt())
                        early = at - System.nanoTime() - 25_000_000L
                    }
                    if (!running) { c.releaseOutputBuffer(outIdx, false); break }
                    c.releaseOutputBuffer(outIdx, at)
                    if (Build.VERSION.SDK_INT < 23 && !told) tell()
                }
            }
        } catch (e: Exception) {
            // no video (decoder busy or the file is bad): the still stays up
        } finally {
            try { codec?.stop() } catch (e: Exception) {}
            codec?.release()
            ex.release()
        }
    }

    private companion object {
        /** Input buffers handed to the decoder in one go, at most. */
        const val FEED_MAX = 8
    }
}
