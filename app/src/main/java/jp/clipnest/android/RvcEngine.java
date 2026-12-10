package jp.clipnest.android;

import ai.onnxruntime.*;
import ai.onnxruntime.providers.NNAPIFlags;
import android.os.Build;
import org.json.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.*;

/** All four neural stages run in this process using Android's ARM64 ONNX Runtime. */
public final class RvcEngine implements AutoCloseable {
    public record Output(float[] mixed,float[] voice,float[] background,JSONObject timings) {}
    final ModelStore store;
    final JSONObject manifest;
    final OrtEnvironment environment=OrtEnvironment.getEnvironment();
    final Map<String,OrtSession> sessions=new HashMap<>();
    final Set<String> nnapiSessions=new HashSet<>();
    final int inferenceThreads=Math.max(2,Math.min(8,Runtime.getRuntime().availableProcessors()));
    final Set<OrtSession.RunOptions> running=ConcurrentHashMap.newKeySet();
    final BooleanSupplier cancelled;
    final Consumer<String> progress;
    final boolean allowAccelerator;
    final boolean fastSeparation;
    final boolean fastPitch;
    final ThreadLocal<TaskContext> task=new ThreadLocal<>();
    record TaskContext(BooleanSupplier cancelled,Consumer<String> progress,boolean fastSeparation,boolean fastPitch) {}

    public RvcEngine(ModelStore store,JSONObject manifest,BooleanSupplier cancelled,Consumer<String> progress) throws OrtException {
        this(store,manifest,cancelled,progress,true,false,false);
    }
    public RvcEngine(ModelStore store,JSONObject manifest,BooleanSupplier cancelled,Consumer<String> progress,boolean allowAccelerator) throws OrtException {
        this(store,manifest,cancelled,progress,allowAccelerator,false,false);
    }
    public RvcEngine(ModelStore store,JSONObject manifest,BooleanSupplier cancelled,Consumer<String> progress,boolean allowAccelerator,boolean fastSeparation) throws OrtException {
        this(store,manifest,cancelled,progress,allowAccelerator,fastSeparation,false);
    }
    public RvcEngine(ModelStore store,JSONObject manifest,BooleanSupplier cancelled,Consumer<String> progress,boolean allowAccelerator,boolean fastSeparation,boolean fastPitch) throws OrtException {
        this.store=store; this.manifest=manifest; this.cancelled=cancelled; this.progress=progress;
        this.allowAccelerator=allowAccelerator;this.fastSeparation=fastSeparation;this.fastPitch=fastPitch;
        environment.setTelemetry(false);
    }
    BooleanSupplier cancellation() { TaskContext value=task.get(); return value==null?cancelled:value.cancelled(); }
    Consumer<String> progress() { TaskContext value=task.get(); return value==null?progress:value.progress(); }
    boolean useFastSeparation() { TaskContext value=task.get(); return value==null?fastSeparation:value.fastSeparation(); }
    boolean useFastPitch() { TaskContext value=task.get(); return value==null?fastPitch:value.fastPitch(); }
    void check() throws IOException { ModelStore.cancelled(cancellation()); }
    void stage(String value) throws IOException { check(); progress().accept(value); }
    public static boolean supportsNnapiAcceleration() {
        String vendor=(Build.SOC_MANUFACTURER+" "+Build.HARDWARE).toLowerCase(Locale.ROOT);
        return Build.VERSION.SDK_INT>=29&&(vendor.contains("qualcomm")||vendor.contains("qti")||vendor.contains("qcom"));
    }
    public String deviceUsed() { return nnapiSessions.isEmpty()?"cpu":"nnapi+cpu"; }
    public String backend() { return nnapiSessions.isEmpty()?"ONNX Runtime CPU / "+inferenceThreads+" threads":"Android NNAPI (MDX-Net) + ONNX Runtime CPU"; }
    public void cancel() {
        for (OrtSession.RunOptions options:running)
            try { options.setTerminate(true); } catch (OrtException | IllegalStateException ignored) {}
    }
    synchronized OrtSession session(String name) throws Exception {
        check();
        if (!sessions.containsKey(name)) {
            progress().accept(name+" モデルを読み込み中");
            boolean accelerate=allowAccelerator&&name.equals("mdx")&&supportsNnapiAcceleration();
            try {
                sessions.put(name,createSession(name,accelerate));
                if(accelerate)nnapiSessions.add(name);
            } catch(OrtException acceleratedFailure) {
                if(!accelerate)throw acceleratedFailure;
                android.util.Log.w("ClipNestRvc","NNAPI MDX-Net initialization failed; using optimized CPU",acceleratedFailure);
                sessions.put(name,createSession(name,false));
            }
        }
        check(); return sessions.get(name);
    }
    OrtSession createSession(String name,boolean nnapi)throws OrtException {
        try(OrtSession.SessionOptions options=new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(inferenceThreads);options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            options.setCPUArenaAllocator(false);options.setMemoryPatternOptimization(false);
            // The ARM64 emulator advertises SME but traps RDSVL. Real Qualcomm
            // hardware keeps KleidiAI enabled for optimized matrix kernels.
            if(!supportsNnapiAcceleration())options.addConfigEntry("mlas.disable_kleidiai","1");
            options.addConfigEntry("session.intra_op.allow_spinning","0");
            options.addConfigEntry("session.inter_op.allow_spinning","0");
            // Preserve FP32. Disable NNAPI's slow reference CPU; unsupported nodes
            // remain on ONNX Runtime's optimized CPU execution provider.
            if(nnapi)options.addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED));
            return environment.createSession(new File(store.active(),name+".onnx").getPath(),options);
        }
    }
    OnnxTensor tensor(float[] data,long...shape) throws OrtException {
        return OnnxTensor.createTensor(environment,FloatBuffer.wrap(data),shape);
    }
    OnnxTensor tensor(long[] data,long...shape) throws OrtException {
        return OnnxTensor.createTensor(environment,LongBuffer.wrap(data),shape);
    }
    float[][] infer(String name,Map<String,OnnxTensor> inputs,int...sizes) throws Exception {
        try {
            OrtSession model=session(name);
            try (OrtSession.RunOptions options=new OrtSession.RunOptions()) {
                running.add(options); check();
                try (OrtSession.Result result=model.run(inputs,options)) {
                    check();
                    if (result.size()!=sizes.length) throw new IOException("モデルの出力数が異なります。");
                    float[][] output=new float[sizes.length][];
                    for (int i=0;i<sizes.length;i++) {
                        if (!(result.get(i) instanceof OnnxTensor value)) throw new IOException("モデルの出力形式が不正です。");
                        FloatBuffer buffer=value.getFloatBuffer();
                        if (buffer.remaining()!=sizes[i]) throw new IOException("モデルの出力サイズが異なります。");
                        output[i]=new float[sizes[i]]; buffer.get(output[i]); AudioDsp.checkFinite(output[i]);
                    }
                    return output;
                } finally { running.remove(options); }
            }
        } finally { for (OnnxTensor tensor:inputs.values()) tensor.close(); }
    }
    static double elapsed(long start) { return (System.nanoTime()-start)/1e9; }
    static double[] coefficients(JSONObject object,String name) throws JSONException {
        JSONArray values=object.getJSONArray(name); double[] out=new double[values.length()];
        for (int i=0;i<out.length;i++) out[i]=values.getDouble(i); return out;
    }
    public Output convert(float[] input,int semitones) throws Exception { return convertCore(input,semitones); }
    public Output convert(float[] input,int semitones,BooleanSupplier cancelled,Consumer<String> progress) throws Exception {
        return convert(input,semitones,cancelled,progress,fastSeparation,fastPitch);
    }
    public Output convert(float[] input,int semitones,BooleanSupplier cancelled,Consumer<String> progress,boolean fastSeparation) throws Exception {
        return convert(input,semitones,cancelled,progress,fastSeparation,false);
    }
    public Output convert(float[] input,int semitones,BooleanSupplier cancelled,Consumer<String> progress,boolean fastSeparation,boolean fastPitch) throws Exception {
        task.set(new TaskContext(cancelled,progress,fastSeparation,fastPitch));
        try { return convertCore(input,semitones); }
        finally { task.remove(); }
    }
    private Output convertCore(float[] input,int semitones) throws Exception {
        if (input.length!=AudioDsp.CHUNK*2||Math.abs(semitones)>12) throw new IOException("変換条件が不正です。");
        AudioDsp.checkFinite(input); long all=System.nanoTime(), step=all;
        JSONObject timings=new JSONObject();
        int n=AudioDsp.CHUNK;
        boolean fast=useFastSeparation();
        stage(fast?"1 / 4  軽量処理で声を抽出中":"1 / 4  MDX-Netで人声とBGMを分離中");
        float[] vocalStereo;
        double compensation;
        if(fast){vocalStereo=AudioDsp.fastVocal(input);compensation=1;}
        else{
            float[] spectrum=AudioDsp.mdxSpectrum(input);
            float[] separated=infer("mdx",Map.of("input",tensor(spectrum,1,4,AudioDsp.MDX_BINS,AudioDsp.MDX_FRAMES)),
                    4*AudioDsp.MDX_BINS*AudioDsp.MDX_FRAMES)[0];
            vocalStereo=AudioDsp.mdxInverse(separated);
            compensation=manifest.getJSONObject("separator").getDouble("compensate");
        }
        float[] background=new float[2*n], vocal=new float[n];
        for (int c=0;c<2;c++) for (int i=0;i<n;i++) {
            float v=(float)(vocalStereo[c*n+i]*compensation);
            background[c*n+i]=input[c*n+i]-v; vocal[i]+=v*.5f;
        }
        timings.put("separationSeconds",elapsed(step)); step=System.nanoTime();
        stage("2 / 4  声の特徴を解析中");
        float[] mono=AudioDsp.resample(vocal,44100,16000);
        JSONObject hp=manifest.getJSONObject("highpass");
        float[] contextual=AudioDsp.context(AudioDsp.highpass(mono,coefficients(hp,"b"),coefficients(hp,"a"),coefficients(hp,"zi")));
        float[] features=infer("features",Map.of("audio",tensor(contextual,1,96320)),600*768)[0];
        timings.put("featuresSeconds",elapsed(step)); step=System.nanoTime();
        stage("3 / 4  音程を解析中");
        boolean lightweightPitch=useFastPitch();float[] pitch;
        if(lightweightPitch)pitch=AudioDsp.fastPitch(contextual,semitones);
        else{
            float[] mel=AudioDsp.mel(contextual,store.melBank());
            float[] salience=infer("pitch",Map.of("mel",tensor(mel,1,128,608)),608*360)[0];
            pitch=AudioDsp.pitch(salience,semitones);
        }
        timings.put("pitchSeconds",elapsed(step)); step=System.nanoTime();
        stage("4 / 4  選択した声へ変換中");
        int rate=manifest.getInt("sampleRate");
        Random random=new Random();
        float[] latentNoise=new float[192*600],sourceNoise=new float[rate*6];
        for(int i=0;i<latentNoise.length;i++)latentNoise[i]=(float)random.nextGaussian();
        for(int i=0;i<sourceNoise.length;i++)sourceNoise[i]=(float)random.nextGaussian();
        float[] voice=infer("voice",Map.of("features",tensor(features,1,600,768),
                "coarse",tensor(AudioDsp.coarse(pitch),1,600),"pitch",tensor(pitch,1,600),
                "speaker",tensor(new long[]{0},1),"latent_noise",tensor(latentNoise,1,192,600),
                "source_noise",tensor(sourceNoise,1,rate*6,1)),rate*6)[0];
        int target=(int)Math.round(n*(double)rate/AudioDsp.RATE), crop=(rate*6-target)/2;
        voice=Arrays.copyOfRange(voice,crop,crop+target);
        matchEnvelope(mono,16000,voice,rate);
        voice=AudioDsp.resample(voice,rate,44100);
        if (voice.length!=n) throw new IOException("変換音声の長さが一致しません。");
        AudioDsp.checkFinite(voice); AudioDsp.checkFinite(background);
        float[] mixed=new float[2*n], stereoVoice=new float[2*n];
        for (int c=0;c<2;c++) for (int i=0;i<n;i++) {
            stereoVoice[c*n+i]=voice[i]; mixed[c*n+i]=voice[i]+background[c*n+i];
        }
        timings.put("voiceSeconds",elapsed(step)); timings.put("totalSeconds",elapsed(all));
        double audioSeconds=n/(double)AudioDsp.RATE;
        timings.put("audioSeconds",audioSeconds); timings.put("realTimeFactor",elapsed(all)/audioSeconds);
        timings.put("backend",backend()); timings.put("sampleRate",44100);
        timings.put("indexUsed",false);timings.put("separationMode",fast?"fast-center":"mdx-net");
        timings.put("pitchMode",lightweightPitch?"autocorrelation":"rmvpe");check();
        return new Output(mixed,stereoVoice,background,timings);
    }

    static double[] rms(float[] signal,int rate) {
        double[] values=new double[(int)Math.round(signal.length/(double)rate*2)+1];
        for (int t=0;t<values.length;t++) {
            double sum=0; int start=t*rate/2-rate/2;
            for (int i=Math.max(0,start);i<Math.min(signal.length,start+rate);i++) sum+=signal[i]*(double)signal[i];
            values[t]=Math.sqrt(sum/rate);
        }
        return values;
    }
    static void matchEnvelope(float[] source,int sourceRate,float[] voice,int rate) {
        double[] a=rms(source,sourceRate),b=rms(voice,rate);
        for (int i=0;i<voice.length;i++) {
            double p=(a.length-1.)*i/(voice.length-1); int j=Math.min(a.length-2,(int)p); double f=p-j;
            double src=a[j]*(1-f)+a[j+1]*f, dst=b[j]*(1-f)+b[j+1]*f;
            voice[i]*=(float)Math.min(8,Math.pow(src/Math.max(1e-6,dst),.75));
        }
    }
    @Override public void close() {
        cancel();
        for (OrtSession session:sessions.values()) try { session.close(); } catch (OrtException ignored) {}
        sessions.clear();nnapiSessions.clear();
    }
}
