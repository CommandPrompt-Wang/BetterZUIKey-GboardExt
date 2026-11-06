package moe.lovefirefly.bzk.gboardext;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;

/**
 * 语音会话的麦克风采集：16k / 单声道 / PCM16，按 <b>40ms = 1280B</b> 一帧交付。
 *
 * <p><b>参数为什么是这几个</b>：Gboard 自己的识别器就是这么开麦的（实测，
 * source=VOICE_RECOGNITION / 16000 / mono / PCM16），而且 40ms/1280B 正好是
 * 讯飞流式听写文档给的推荐节奏 —— 换引擎不用重采样、不用改帧长。
 *
 * <p><b>权限</b>：本模块跑在 Gboard 进程里，用的是 Gboard 的 {@code RECORD_AUDIO}
 * （实测可开麦），不需要我们自己的权限。
 *
 * <p><b>音量</b>：顺手算 RMS 映射到 0..100，喂给 Gboard 的波形回调（{@code kls.d(int)}，
 * 实测 Gboard 自己是 0..100、约 60ms 一次）。
 */
final class AudioSource {

    private static final String TAG = "GboardExt";

    /** 一帧 = 40ms @16k/16bit/mono。 */
    static final int FRAME_BYTES = 1280;

    interface Sink {
        void onFrame(byte[] buf, int len);

        void onLevel(int level);

        void onEnd();

        /** 采集失败时的**原始**原因（异常全文），交给宿主报给用户。 */
        void onError(String raw);
    }

    private final Sink sink;
    private volatile boolean running;
    private AudioRecord record;
    private Thread thread;
    private int levelTick = 0;
    /** 本会话实际读到的帧数（诊断"电平恒 0 / 一句都没收到"用）。 */
    private volatile int frames;
    /** 最近一次失败的原因（原样），{@link #start()} 返回 false 时给宿主用。 */
    private volatile String why = "";

    AudioSource(Sink sink) {
        this.sink = sink;
    }

    /** 失败原因（原样文本）；空串表示没失败过。 */
    String why() {
        return why;
    }

    /** @return 是否成功开始采集（失败时已经把原因写进日志）。 */
    boolean start() {
        final int min = AudioRecord.getMinBufferSize(16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) {
            why = "AudioRecord.getMinBufferSize 返回 " + min;
            Log.w(TAG, "audio: " + why);
            return false;
        }
        final int bufSize = Math.max(min, FRAME_BYTES * 8);
        try {
            record = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize);
        } catch (Throwable tr) {
            why = "AudioRecord 创建失败: " + tr;
            Log.w(TAG, "audio: " + why);
            return false;
        }
        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            why = "AudioRecord 未初始化（麦克风被其他应用占用或未授权）";
            Log.w(TAG, "audio: " + why);
            release();
            return false;
        }
        running = true;
        thread = new Thread(this::loop, "bzk-voice-audio");
        thread.setDaemon(true);
        thread.start();
        return true;
    }

    private void loop() {
        final byte[] frame = new byte[FRAME_BYTES];
        try {
            record.startRecording();
            Log.i(TAG, "audio: record start frame=" + FRAME_BYTES + "B/40ms");
        } catch (Throwable tr) {
            // 这里原来直接 return：既没 release 也没报错，麦被占着、用户只看到"语音框自己关了"
            why = "startRecording 失败: " + tr;
            Log.w(TAG, "audio: " + why);
            running = false;
            release();
            report(why);
            return;
        }
        while (running) {
            final int n;
            try {
                n = record.read(frame, 0, FRAME_BYTES);
            } catch (Throwable tr) {
                why = "read 失败: " + tr;
                Log.w(TAG, "audio: " + why);
                report(why);
                break;
            }
            if (n <= 0) continue;
            frames++;
            try {
                sink.onFrame(frame, n);
            } catch (Throwable tr) {
                Log.w(TAG, "audio: sink threw " + tr);
            }
            // 波形：约每 60ms 报一次（Gboard 自己的节奏），值域 0..100
            if (++levelTick % 2 == 0) {
                try {
                    sink.onLevel(rmsLevel(frame, n));
                } catch (Throwable ignored) {
                }
            }
        }
        running = false;
        release();
        try {
            sink.onEnd();
        } catch (Throwable ignored) {
        }
        Log.i(TAG, "audio: stopped frames=" + frames);
    }

    private void report(String raw) {
        try {
            sink.onError(raw);
        } catch (Throwable ignored) {
        }
    }

    /** RMS → 0..100（系数先取经验值，P0 里对着波形调）。 */
    private static int rmsLevel(byte[] buf, int len) {
        long sum = 0;
        final int samples = len / 2;
        for (int i = 0; i + 1 < len; i += 2) {
            final int s = (short) ((buf[i] & 0xff) | (buf[i + 1] << 8));
            sum += (long) s * s;
        }
        if (samples == 0) return 0;
        final double rms = Math.sqrt((double) sum / samples);
        final int v = (int) (rms / 32768.0 * 100.0 * 3.0);
        return v < 0 ? 0 : (v > 100 ? 100 : v);
    }

    void stop() {
        running = false;
        final Thread t = thread;
        if (t != null) {
            try {
                t.join(500);
            } catch (InterruptedException ignored) {
            }
        }
        release();
    }

    private void release() {
        final AudioRecord r = record;
        record = null;
        if (r == null) return;
        try {
            r.stop();
        } catch (Throwable ignored) {
        }
        try {
            r.release();
        } catch (Throwable ignored) {
        }
    }
}
