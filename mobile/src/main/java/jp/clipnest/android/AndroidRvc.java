package jp.clipnest.android;

import android.content.Context;
import org.json.*;
import java.io.*;
import java.nio.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** The desktop RVC job protocol, implemented by the actual Android ONNX pipeline. */
public final class AndroidRvc {
    private static Context context;
    private static ModelStore store;
    private static volatile RvcEngine engine;
    private static JSONObject model;
    private static final ScheduledExecutorService worker=Executors.newScheduledThreadPool(2);
    private static final LinkedHashMap<String,JSONObject> jobs=new LinkedHashMap<>();
    private static final Map<String,AtomicBoolean> cancellations=new HashMap<>();
    private static final Set<String> active=new HashSet<>();
    private static ScheduledFuture<?> release;
    private static String sessionToken;
    public static void setSessionToken(String token){sessionToken=token;}
    public static synchronized void initialize(Context value){context=value.getApplicationContext();store=new ModelStore(context);}
    private static JSONObject manifest()throws Exception{
        File file=new File(store.active(),"manifest.json");
        try(InputStream input=file.isFile()?new FileInputStream(file):context.getAssets().open("models/manifest.json")){
            return new JSONObject(new String(input.readNBytes(65537),java.nio.charset.StandardCharsets.UTF_8));
        }
    }
    public static synchronized String status()throws Exception{
        JSONObject result=new JSONObject().put("platform","android").put("ffmpeg",true).put("chunkSeconds",5.5)
                .put("startupChunkSeconds",5.5).put("startupBufferSeconds",22).put("parallelChunks",2).put("realtimePipeline",true)
                .put("accelerator",RvcEngine.supportsNnapiAcceleration()?"qualcomm-kleidiai-cpu":"cpu")
                .put("defaultSeparationMode","fastest").put("separationModes",new JSONArray().put("fastest").put("fast").put("quality"));
        try{
            JSONObject info=manifest();
            result.put("available",true).put("runtime",true).put("models",new JSONArray().put(new JSONObject()
                .put("id",info.getString("sourceHash").substring(0,32)).put("name",info.getString("name"))
                .put("sampleRate",info.getInt("sampleRate")).put("version","v2").put("personalOnly",true).put("hasIndex",false)))
                .put("message","5.5秒区間を2本並列で端末内変換し、開始前に最大22秒を準備します。");
        }catch(Exception error){result.put("available",false).put("runtime",false).put("models",new JSONArray()).put("message","Android用モデルパックを読み込んでください。");}
        return result.toString();
    }
    public static synchronized String start(String encoded,String origin)throws Exception{
        if(active.size()>=2)throw new IOException("変換を実行中です。完了または中止を待ってください。");
        JSONObject request=new JSONObject(encoded);String video=request.getString("videoId");
        double start=request.getDouble("start"),seconds=request.getDouble("seconds");int pitch=request.getInt("pitch");
        String separationMode=request.optString("separationMode","fastest");
        if(!video.matches("[A-Za-z0-9_-]{11}")||!Double.isFinite(start)||start<0||start>86400||
            !Double.isFinite(seconds)||seconds<.2||seconds>5.51||Math.abs(pitch)>12||
            !Set.of("fastest","fast","quality").contains(separationMode)||!origin.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}"))
            throw new IOException("変換区間の指定が不正です。");
        if(!request.getString("modelId").matches("[a-f0-9]{32}")||!manifest().getString("sourceHash").startsWith(request.getString("modelId")))throw new IOException("モデルを選び直してください。");
        while(jobs.size()>=6){String oldest=jobs.keySet().iterator().next();jobs.remove(oldest);deleteJob(oldest);}
        String id=UUID.randomUUID().toString().replace("-","");
        JSONObject job=new JSONObject().put("jobId",id).put("videoId",video).put("start",start).put("seconds",seconds)
            .put("separationMode",separationMode).put("state","running").put("stage","音声を取得中");jobs.put(id,job);active.add(id);
        cancellations.put(id,new AtomicBoolean());
        if(release!=null)release.cancel(false);
        worker.execute(()->work(id,request,origin));return job.toString();
    }
    private static File folder(String id){return new File(context.getCacheDir(),"rvc-mobile-"+id);}
    private static void deleteJob(String id)throws IOException{File directory=folder(id);if(directory.exists()){for(File f:Objects.requireNonNull(directory.listFiles()))Files.delete(f.toPath());Files.delete(directory.toPath());}}
    private static synchronized void stage(String id,String text){try{jobs.get(id).put("stage",text);}catch(Exception ignored){}}
    private static void work(String id,JSONObject request,String origin){
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE);
        long started=System.nanoTime();
        try{
            String separationMode=request.getString("separationMode");
            AtomicBoolean cancelled;
            synchronized(AndroidRvc.class){cancelled=cancellations.get(id);}
            if(cancelled==null)throw new InterruptedIOException("中止しました。");
            File output=folder(id);Files.createDirectories(output.toPath());
            double seconds=request.getDouble("seconds");
            JSONArray args=new JSONArray().put(NativeTools.binary("libffmpeg.so")).put("-nostdin").put("-v").put("error")
                .put("-rw_timeout").put("150000000").put("-headers").put("Cookie: clipnest_session="+sessionToken+"\r\n");
            if(request.getDouble("start")>0)args.put("-ss").put(String.valueOf(request.getDouble("start")));
            args.put("-i").put(origin+"/api/media/"+request.getString("videoId")+"?format=m4a").put("-t").put(String.valueOf(seconds))
                .put("-vn").put("-ac").put("2").put("-ar").put("44100").put("-c:a").put("pcm_s16le").put(new File(output,"input.wav").getPath());
            JSONObject decoded=new JSONObject(NativeTools.execute(args.toString(),null,180,id));
            if(decoded.getInt("returncode")!=0){
                String detail=decoded.optString("stderr","").replaceAll("https?://\\S+","<url>")
                    .replaceAll("(?i)cookie:[^\\r\\n]*","cookie:<redacted>");
                android.util.Log.w("ClipNestMobile","FFmpeg audio extraction failed ("+decoded.getInt("returncode")+"): "+detail.substring(0,Math.min(detail.length(),1600)));
                throw new IOException("動画の音声を取得できません。原音の再生とyt-dlpの更新を確認してください。");
            }
            ModelStore.cancelled(cancelled::get);
            WaveFile.Audio audio;
            try(InputStream input=new FileInputStream(new File(output,"input.wav"))){audio=WaveFile.read(input);}
            if(audio.frames()<Math.round(seconds*44100)-2205)throw new IOException("指定した区間の音声が途中で終了しました。");
            boolean reused=engine!=null;
            RvcEngine processor=acquireEngine(id,cancelled);
            RvcEngine.Output result=processor.convert(WaveFile.at44100(audio),request.getInt("pitch"),cancelled::get,
                    value->stage(id,value.startsWith("1 / 4")?"人声とBGMを分離中":"RVCで声を変換中"),
                    !separationMode.equals("quality"),separationMode.equals("fastest"));
            ModelStore.cancelled(cancelled::get);stage(id,"再生用の音声を準備中");
            int frames=Math.min(audio.frames(),(int)Math.round(seconds*44100));
            boolean compact=separationMode.equals("fastest");
            writeStem(new File(output,"voice.wav"),result.voice(),frames,compact);
            writeStem(new File(output,"background.wav"),result.background(),frames,compact);
            synchronized(AndroidRvc.class){jobs.get(id).put("state","done").put("stage","完了").put("duration",frames/44100.)
                .put("processingSeconds",Math.round((System.nanoTime()-started)/1_000_000.)/1000.)
                .put("separationMode",separationMode)
                .put("audioEncoding",compact?"pcm-s16le":"pcm-f32le")
                .put("deviceUsed",processor.deviceUsed()).put("backend",processor.backend()).put("modelsReused",reused);}
        }catch(Exception|OutOfMemoryError error){
            android.util.Log.w("ClipNestMobile","RVC job failed",error);
            AtomicBoolean flag;
            synchronized(AndroidRvc.class){flag=cancellations.get(id);try{jobs.get(id).put("state",flag!=null&&flag.get()?"cancelled":"error")
                .put("message",flag!=null&&flag.get()?"変換を中止しました。":error instanceof IOException?error.getMessage():"端末内変換に失敗しました。モデル・空きメモリを確認してください。");}catch(Exception ignored){}}
        }finally{
            synchronized(AndroidRvc.class){active.remove(id);cancellations.remove(id);
                if(active.isEmpty())release=worker.schedule(AndroidRvc::releaseEngine,2,TimeUnit.MINUTES);}
        }
    }
    private static synchronized RvcEngine acquireEngine(String id,AtomicBoolean cancelled)throws Exception{
        if(engine==null){stage(id,"モデルを準備中（初回は展開します）");store.recover();model=store.prepare(cancelled::get);
            // On the connected SM8550, NNAPI made the two-chunk steady-state
            // workload slower. ORT CPU with Qualcomm's KleidiAI kernels and all
            // eight cores was the fastest quality-preserving configuration.
            engine=new RvcEngine(store,model,()->false,value->{},false);}
        return engine;
    }
    private static void writeStem(File file,float[] audio,int frames,boolean compact)throws IOException{
        int bytesPerFrame=compact?4:8;
        ByteBuffer b=ByteBuffer.allocate(44+frames*bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46464952).putInt(36+frames*bytesPerFrame).putInt(0x45564157).putInt(0x20746d66).putInt(16)
            .putShort((short)(compact?1:3)).putShort((short)2).putInt(44100).putInt(44100*bytesPerFrame)
            .putShort((short)bytesPerFrame).putShort((short)(compact?16:32)).putInt(0x61746164).putInt(frames*bytesPerFrame);
        for(int i=0;i<frames;i++)for(int c=0;c<2;c++){
            float value=audio[c*AudioDsp.CHUNK+i];
            if(compact)b.putShort((short)Math.round(Math.max(-1,Math.min(1,value))*32767));else b.putFloat(value);
        }
        Files.write(file.toPath(),b.array());
    }
    public static synchronized String get(String id)throws Exception{if(!jobs.containsKey(id))throw new IOException("変換結果が見つかりません。");return jobs.get(id).toString();}
    public static synchronized String audioPath(String id,String stem)throws Exception{
        if(!Set.of("voice","background").contains(stem)||!new JSONObject(get(id)).getString("state").equals("done"))throw new IOException("変換はまだ完了していません。");
        return new File(folder(id),stem+".wav").getPath();
    }
    public static synchronized String cancel(String id)throws Exception{
        AtomicBoolean flag=cancellations.get(id);
        // Cancelling one stale prefetch must not terminate the sibling ONNX run.
        // The flag is checked immediately after the current neural stage.
        if(flag!=null){flag.set(true);NativeTools.cancel(id);}
        return get(id);
    }
    public static synchronized void cancelActive(){
        for(String id:new ArrayList<>(active))try{cancel(id);}catch(Exception ignored){}
        if(engine!=null)engine.cancel();
    }
    private static synchronized void releaseEngine(){if(engine!=null){engine.close();engine=null;model=null;}}
    public static synchronized boolean isBusy(){return !active.isEmpty();}
    public static synchronized void modelChanged(){if(!active.isEmpty())throw new IllegalStateException("変換を中止してから読み込んでください。");releaseEngine();}
}
