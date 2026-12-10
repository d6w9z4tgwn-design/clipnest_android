package jp.clipnest.android;

import android.content.Context;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.ffmpeg.FFmpeg;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** App-private Android executables. Not exposed to JavaScript or external Intents. */
public final class NativeTools {
    private static Context context;
    private static File bundledYtdlp;
    private static final Map<String,Process> processes=new ConcurrentHashMap<>();
    public static synchronized void initialize(Context value)throws Exception{
        if(context!=null)return;
        YoutubeDL.getInstance().init(value); FFmpeg.getInstance().init(value);
        context=value.getApplicationContext();
        File directory=new File(context.getNoBackupFilesDir(),"clipnest-tools");java.nio.file.Files.createDirectories(directory.toPath());
        bundledYtdlp=new File(directory,"yt-dlp");
        try(InputStream input=context.getAssets().open("tools/yt-dlp")){
            java.nio.file.Files.copy(input,bundledYtdlp.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }
    static File packages(){return new File(context.getNoBackupFilesDir(),"youtubedl-android/packages");}
    static String binary(String name){return new File(context.getApplicationInfo().nativeLibraryDir,name).getPath();}
    public static String paths()throws Exception{
        return new JSONObject().put("python",binary("libpython.so")).put("ffmpeg",binary("libffmpeg.so"))
            .put("quickjs",binary("libqjs.so")).put("ytdlp",bundledYtdlp.getPath()).toString();
    }
    public static void cancel(String id){Process p=processes.get(id);if(p!=null)p.destroyForcibly();}
    public static String execute(String encoded,String input,int timeout,String id)throws Exception{
        JSONArray arguments=new JSONArray(encoded);List<String> command=new ArrayList<>();
        for(int i=0;i<arguments.length();i++)command.add(arguments.getString(i));
        if(command.isEmpty()||!Set.of(binary("libpython.so"),binary("libffmpeg.so"),binary("libqjs.so")).contains(command.get(0)))
            throw new IOException("実行形式が不正です。");
        ProcessBuilder builder=new ProcessBuilder(command);
        Map<String,String> env=builder.environment();
        // The subprocess uses its own Python distribution, not Chaquopy's bootstrap/sitecustomize.
        for(String key:new String[]{"PYTHONPATH","PYTHONSTARTUP","PYTHONEXECUTABLE","PYTHONUSERBASE","PYTHONINSPECT"})env.remove(key);
        env.put("PYTHONNOUSERSITE","1");
        env.put("LD_LIBRARY_PATH",new File(packages(),"python/usr/lib")+":"+new File(packages(),"ffmpeg/usr/lib"));
        env.put("PYTHONHOME",new File(packages(),"python/usr").getPath());
        env.put("SSL_CERT_FILE",new File(packages(),"python/usr/etc/tls/cert.pem").getPath());
        env.put("TMPDIR",context.getCacheDir().getPath());
        Process process=builder.start();processes.put(id,process);
        ExecutorService readers=Executors.newFixedThreadPool(2);
        Future<String> stdout=readers.submit(()->read(process.getInputStream(),process));
        Future<String> stderr=readers.submit(()->read(process.getErrorStream(),process));
        try{
            try(OutputStream stream=process.getOutputStream()){if(input!=null)stream.write(input.getBytes(StandardCharsets.UTF_8));}
            if(!process.waitFor(Math.min(300,Math.max(1,timeout)),TimeUnit.SECONDS)){
                process.destroyForcibly();throw new IOException("処理がタイムアウトしました。");
            }
            return new JSONObject().put("returncode",process.exitValue()).put("stdout",stdout.get(10,TimeUnit.SECONDS))
                .put("stderr",stderr.get(10,TimeUnit.SECONDS)).toString();
        }finally{process.destroyForcibly();processes.remove(id,process);readers.shutdownNow();}
    }
    private static String read(InputStream input,Process process)throws IOException{
        try(input;ByteArrayOutputStream output=new ByteArrayOutputStream()){
            byte[] buffer=new byte[65536];int total=0;
            for(int n;(n=input.read(buffer))!=-1;){
                if((total+=n)>32*1024*1024){process.destroyForcibly();throw new IOException("応答サイズが上限を超えました。");}
                output.write(buffer,0,n);
            }
            return output.toString(StandardCharsets.UTF_8);
        }
    }
}
