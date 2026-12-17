package com.postcog.yue2.runtime.engine;

import com.postcog.yue2.core.Samples;
import com.postcog.yue2.core.engine.*;
import com.postcog.yue2.core.protocol.*;
import java.nio.charset.StandardCharsets;

public class Harness {
    public static void main(String[] a) throws Exception {
        System.load(a[0]);
        double duration = Double.parseDouble(a[4]);
        int steps = Integer.parseInt(a[5]);
        long cancelAfterMs = a.length > 6 ? Long.parseLong(a[6]) : -1;
        SongRequest req = new SongRequest(Samples.STYLE, Samples.LYRICS, Cot.FULL, 831001L, Boolean.getBoolean("noabc") ? null : Samples.ABC, null, "song");
        EngineOptions opt = new EngineOptions(duration, steps, "mp3", 2, ComputeDevice.AUTO, NpuPowerMode.BURST, NpuSessions.AUTO, true, FaultMode.AUTO, HeatMode.EASE);
        EndingPlan end = EndingPlan.Companion.of(req, opt);
        String json = EngineRequest.INSTANCE.toJson(req, opt);
        int maxSeq = EngineRequest.INSTANCE.maxSeq(req, opt);
        System.out.println("version=" + NativeEngine.nativeVersion() + " max_seq=" + maxSeq);
        if (cancelAfterMs > 0) new Thread(() -> { try { Thread.sleep(cancelAfterMs); } catch (Exception e) {} NativeEngine.nativeCancel(); }).start();
        // -Dpause_ms=5000: one full heat pause of that length, from 20 s into the job
        int pause = Integer.getInteger("pause_ms", 0);
        if (pause > 0) new Thread(() -> { try { Thread.sleep(20000); NativeEngine.nativeRest(-1); Thread.sleep(pause); NativeEngine.nativeRest(0); } catch (Exception e) {} }).start();
        long t0 = System.currentTimeMillis();
        String res = NativeEngine.nativeGenerate(json, a[1], a[2], a[3], maxSeq, Integer.getInteger("threads", 2), "auto", a.length > 7 ? Integer.parseInt(a[7]) : 0,
            end == null ? 0 : end.getStartFrame(), end == null ? 0 : end.getStopFrame(), end == null ? 0 : end.getOutroStartFrame(),
            end == null ? "" : end.redrawJson(opt, null), end == null ? 0 : end.getOutroFromFrame(), end == null ? 0 : end.getRestFrames(), line -> {
            String s = new String(line, StandardCharsets.UTF_8);
            EngineProgress p = EngineProgressParser.INSTANCE.parse(s);
            System.out.println(String.format("%7.1fs | %-9s | %s", (System.currentTimeMillis() - t0) / 1000.0, p == null ? "" : p.getStage().name(), s));
        });
        System.out.println("RESULT " + res);
    }
}
