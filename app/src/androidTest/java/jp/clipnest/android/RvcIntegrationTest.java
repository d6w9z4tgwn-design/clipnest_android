package jp.clipnest.android;

import android.content.Context;
import android.os.Build;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.*;
import static org.junit.Assert.*;

/** Real ARM64 Android inference, not mocked fixtures. Requires a personal-model build. */
@RunWith(AndroidJUnit4.class)
public final class RvcIntegrationTest {
    static float[] sample(Context context)throws Exception{
        try(InputStream stream=context.getAssets().open("sample.wav")){return WaveFile.at44100(WaveFile.read(stream));}
    }
    @Test public void separatesConvertsAndPreservesDuration()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String[] assets=context.getAssets().list("models");
        Assume.assumeTrue("Build with -PpersonalModels=true",assets!=null&&assets.length>=6);
        ModelStore store=new ModelStore(context);store.recover();
        JSONObject manifest=store.prepare(()->false);
        float[] input=sample(context);
        JSONArray runs=new JSONArray();
        try(RvcEngine engine=new RvcEngine(store,manifest,()->false,value->android.util.Log.i("ClipNestTest",value),false)){
            for(int attempt=0;attempt<2;attempt++){
                RvcEngine.Output result=engine.convert(input,0);
                assertEquals(AudioDsp.CHUNK*2,result.mixed().length);
                assertEquals(AudioDsp.CHUNK*2,result.voice().length);
                AudioDsp.checkFinite(result.voice());AudioDsp.checkFinite(result.background());
                double power=0,difference=0;
                for(int i=0;i<input.length;i++){
                    power+=result.voice()[i]*(double)result.voice()[i];
                    difference+=Math.pow(result.mixed()[i]-input[i],2);
                    assertEquals(result.voice()[i]+result.background()[i],result.mixed()[i],1e-6);
                }
                assertTrue("Converted voice must not be silent",power/input.length>1e-7);
                assertTrue("Conversion must not simply return the input",difference/input.length>1e-7);
                runs.put(result.timings());
            }
        }
        JSONObject report=new JSONObject().put("device",Build.MODEL).put("android",Build.VERSION.RELEASE)
                .put("model",manifest.getString("name")).put("runs",runs);
        Files.write(new File(context.getFilesDir(),"instrumentation-report.json").toPath(),report.toString(2).getBytes(StandardCharsets.UTF_8));
        try(RvcEngine cancelled=new RvcEngine(store,manifest,()->true,value->{})){
            assertThrows(InterruptedIOException.class,()->cancelled.convert(input,0));
        }
    }

    @Test public void sharedSessionsConvertTwoChunksConcurrently()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String[] assets=context.getAssets().list("models");
        Assume.assumeTrue("Build with -PpersonalModels=true",assets!=null&&assets.length>=6);
        ModelStore store=new ModelStore(context);store.recover();JSONObject manifest=store.prepare(()->false);
        float[] input=sample(context);
        try(RvcEngine engine=new RvcEngine(store,manifest,()->false,value->{},false,true,true)){
            RvcEngine.Output warm=engine.convert(input,0); // Warm all four shared sessions before measuring throughput.
            android.util.Log.i("ClipNestTest","Warm single 5.5-second chunk: "+warm.timings());
            ExecutorService pool=Executors.newFixedThreadPool(2);long started=System.nanoTime();
            try{
                Future<RvcEngine.Output> first=pool.submit(()->engine.convert(input,0,()->false,value->{}));
                Future<RvcEngine.Output> second=pool.submit(()->engine.convert(input,0,()->false,value->{}));
                RvcEngine.Output firstResult=first.get(120,TimeUnit.SECONDS),secondResult=second.get(120,TimeUnit.SECONDS);
                assertEquals(AudioDsp.CHUNK*2,firstResult.mixed().length);
                assertEquals(AudioDsp.CHUNK*2,secondResult.mixed().length);
                double seconds=(System.nanoTime()-started)/1e9;
                android.util.Log.i("ClipNestTest","Two concurrent 5.5-second chunks: "+seconds+" seconds");
                android.util.Log.i("ClipNestTest","Concurrent chunk timings: "+firstResult.timings()+" / "+secondResult.timings());
                double warmSeconds=warm.timings().getDouble("totalSeconds");
                // Compare within the same thermally variable VM. This catches duplicate model
                // loading and deadlocks without treating emulator host load as device performance.
                assertTrue("Concurrent shared-session pipeline is unexpectedly slow",seconds<warmSeconds*2.25);
            }finally{pool.shutdownNow();}
        }
    }
}
