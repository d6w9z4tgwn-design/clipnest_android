package jp.clipnest.android;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Small offline first milestone; intentionally does not impersonate a finished YouTube client. */
public final class MainActivity extends Activity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final AtomicBoolean cancelled=new AtomicBoolean();
    private final List<View> idleControls=new ArrayList<>();
    private volatile RvcEngine engine;
    private boolean busy, destroyed, prepared;
    private ModelStore store;
    private TextView status,modelLabel,inputLabel,metrics,pitchLabel;
    private ProgressBar progress;
    private Button cancel,convert,originalPlay,convertedPlay,voicePlay,saveReport;
    private CheckBox repeat;
    private SeekBar pitch;
    private Uri inputUri;
    private MediaPlayer player;
    private AudioFocusRequest focus;
    private File originalFile,mixedFile,voiceFile;
    private String report;
    private static final int WAV=20,MODEL=21,REPORT=22;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state); store=new ModelStore(this);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        ScrollView scroll=new ScrollView(this); scroll.setFillViewport(true);
        LinearLayout page=column(); page.setPadding(dp(20),dp(16),dp(20),dp(32)); scroll.addView(page);
        page.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(dp(20)+bars.left,dp(16)+bars.top,dp(20)+bars.right,dp(32)+bars.bottom); return insets;
        });
        text(page,"CLIPNEST  /  ANDROID",12,0xffa6b9ff,true);
        text(page,"声を変える、端末だけで。",27,Color.WHITE,true);
        text(page,"RVC Lab · 0.1.0 · 個人用の実験版",13,0xffa2a6b5,false);
        text(page,"5.5秒の音声で、人声分離とRVCの動作・速度を確認します。YouTube再生との統合はまだ含みません。",14,0xffc2c5d1,false);

        LinearLayout models=card(page);
        text(models,"01  変換する声",17,Color.WHITE,true);
        modelLabel=text(models,"モデルを準備してください",14,0xffc2c5d1,false);
        button(models,"内蔵モデルを準備",()->task(()->{
            store.recover(); JSONObject info=store.prepare(cancelled::get);
            ui(()->{prepared=true; modelLabel.setText(info.optString("name","RVCモデル")); status.setText("準備できました。サンプルで変換を試せます。");});
        }));
        button(models,"Android用モデルパックを読み込む",()->new AlertDialog.Builder(this)
                .setTitle("信頼できるモデルだけを使用")
                .setMessage("ClipNest用に変換した.zipを読み込みます。.pthや.indexの直接読み込みには未対応です。取り込みに成功すると現在のモデルを置き換えます。")
                .setNegativeButton("キャンセル",null).setPositiveButton("ファイルを選択",(d,w)->choose(MODEL,"application/zip")).show());
        text(models,"モデル・音声は端末内で処理します。このテスト版に通信権限はありません。",12,0xffa2a6b5,false);

        LinearLayout source=card(page);
        text(source,"02  テストする音声",17,Color.WHITE,true);
        inputLabel=text(source,"内蔵サンプル（日本語＋BGM・5.5秒）",14,0xffc2c5d1,false);
        button(source,"サンプルを使う",()->{inputUri=null; inputLabel.setText("内蔵サンプル（日本語＋BGM・5.5秒）"); invalidateAudio();});
        button(source,"WAVを選択する",()->choose(WAV,"audio/*"));
        text(source,"PCM16 / Float32 WAVに対応。選んだ音声の先頭5.5秒を使います。録音権限は不要です。",12,0xffa2a6b5,false);
        pitchLabel=text(source,"音程補正  0 半音",14,0xffc2c5d1,false);
        pitch=new SeekBar(this); pitch.setMax(24); pitch.setProgress(12);
        pitch.setContentDescription("音程補正（半音）"); source.addView(pitch,new LinearLayout.LayoutParams(-1,dp(48))); idleControls.add(pitch);
        pitch.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int value,boolean user){pitchLabel.setText("音程補正  "+(value-12)+" 半音");}
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){invalidateAudio();}
        });
        repeat=new CheckBox(this); repeat.setText("2回計測する（初回／モデル読込後の比較）"); source.addView(repeat); idleControls.add(repeat);

        LinearLayout run=card(page);
        text(run,"03  変換・聴き比べ",17,Color.WHITE,true);
        convert=button(run,"声を変えて計測",this::convert);
        convert.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xffa6b9ff)); convert.setTextColor(0xff111426);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal); progress.setIndeterminate(true); progress.setVisibility(View.GONE); run.addView(progress);
        status=text(run,"モデルの準備後に開始できます。",14,0xffd9deef,false); status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        cancel=new Button(this); cancel.setText("変換を中止"); cancel.setOnClickListener(v->cancelWork()); cancel.setEnabled(false); run.addView(cancel);
        originalPlay=button(run,"元の音声を再生",()->play(originalFile));
        convertedPlay=button(run,"変換後を再生（BGMあり）",()->play(mixedFile));
        voicePlay=button(run,"変換した声だけ再生",()->play(voiceFile));
        button(run,"再生を止める",this::stopPlayback);
        metrics=text(run,"計測結果はここに表示されます。",14,0xffc2c5d1,false);
        saveReport=button(run,"診断結果を保存",()->{
            Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_TITLE,"clipnest-android-diagnostics.json"); startActivityForResult(intent,REPORT);
        });
        text(page,"AQUOS R8 Pro向け · ARM64 / Android 13以降\n変換中は画面を開いたままにしてください。初回はモデル読み込みに時間がかかります。バックグラウンドへ移ると安全のため中止します。",12,0xffa2a6b5,false);
        setContentView(scroll); updateControls();
    }

    private int dp(int x){return Math.round(getResources().getDisplayMetrics().density*x);}
    private LinearLayout column(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.VERTICAL);return v;}
    private LinearLayout card(LinearLayout parent){
        LinearLayout v=column(); v.setPadding(dp(16),dp(14),dp(16),dp(16));
        GradientDrawable background=new GradientDrawable(); background.setColor(0xff1b1d25); background.setCornerRadius(dp(18)); v.setBackground(background);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.topMargin=dp(18); parent.addView(v,lp); return v;
    }
    private TextView text(LinearLayout parent,String value,int size,int color,boolean bold){
        TextView v=new TextView(this);v.setText(value);v.setTextSize(size);v.setTextColor(color);v.setPadding(0,dp(6),0,dp(8));
        if(bold)v.setTypeface(Typeface.DEFAULT,Typeface.BOLD); parent.addView(v);return v;
    }
    private Button button(LinearLayout parent,String value,Runnable action){
        Button b=new Button(this); b.setText(value);b.setAllCaps(false);b.setMinHeight(dp(48));b.setOnClickListener(v->action.run());parent.addView(b);idleControls.add(b);return b;
    }
    private void ui(Runnable action){runOnUiThread(()->{if(!destroyed)action.run();});}
    private interface Work{void run()throws Exception;}
    private void task(Work action){
        if(busy)return; stopPlayback(); busy=true;cancelled.set(false);updateControls();
        progress.setVisibility(View.VISIBLE);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        worker.execute(()->{
            try{action.run();}
            catch(Exception error){
                android.util.Log.w("ClipNestRvcLab","Local task failed",error);
                ui(()->status.setText(cancelled.get()?"中止しました。":friendly(error)));
            }catch(OutOfMemoryError error){ui(()->status.setText("メモリが不足しました。他のアプリを閉じて再試行してください。"));}
            finally{engine=null;ui(()->{busy=false;progress.setVisibility(View.GONE);getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);updateControls();});}
        });
    }
    private String friendly(Exception error){
        if(error instanceof IOException&&error.getMessage()!=null&&!error.getMessage().contains("/"))return error.getMessage();
        return "処理できませんでした。Android用モデルと音声形式を確認して再試行してください。";
    }
    private void updateControls(){
        for(View view:idleControls)view.setEnabled(!busy);
        cancel.setEnabled(busy);convert.setEnabled(!busy&&prepared);
        originalPlay.setEnabled(!busy&&originalFile!=null);convertedPlay.setEnabled(!busy&&mixedFile!=null);voicePlay.setEnabled(!busy&&voiceFile!=null);
        saveReport.setEnabled(!busy&&report!=null);
    }
    private void invalidateAudio(){
        stopPlayback();originalFile=mixedFile=voiceFile=null;report=null;
        metrics.setText("計測結果はここに表示されます。");updateControls();
    }
    private void choose(int request,String mime){
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime),request);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(result!=RESULT_OK||data==null||data.getData()==null)return;Uri uri=data.getData();
        if(request==WAV){inputUri=uri;inputLabel.setText("選択したWAV（先頭5.5秒）");invalidateAudio();}
        if(request==MODEL)task(()->{try(InputStream input=getContentResolver().openInputStream(uri)){
            if(input==null)throw new IOException("ファイルを開けません。");
            JSONObject info=store.importPack(input,cancelled::get);
            ui(()->{prepared=true;modelLabel.setText(info.optString("name"));status.setText("モデルを登録しました。");invalidateAudio();});
        }});
        if(request==REPORT&&report!=null){
            String snapshot=report;
            task(()->{try(OutputStream output=getContentResolver().openOutputStream(uri,"w")){
                if(output==null)throw new IOException("保存先を開けません。"); output.write(snapshot.getBytes(StandardCharsets.UTF_8));ui(()->status.setText("診断結果を保存しました。音声は含まれません。"));
            }});
        }
    }
    private void convert(){
        Uri selected=inputUri;int semitones=pitch.getProgress()-12;boolean twice=repeat.isChecked();
        invalidateAudio();task(()->{
            ui(()->status.setText("モデルと音声を確認中"));
            JSONObject model=store.verify(store.active(),cancelled::get);
            float[] source;
            try(InputStream input=selected==null?getAssets().open("sample.wav"):getContentResolver().openInputStream(selected)){
                if(input==null)throw new IOException("音声を開けません。");source=WaveFile.at44100(WaveFile.read(input));
            }
            JSONArray runs=new JSONArray();
            RvcEngine.Output result;
            try(RvcEngine processor=new RvcEngine(store,model,cancelled::get,value->ui(()->status.setText(value)),false)){
                engine=processor;result=processor.convert(source,semitones);runs.put(result.timings());
                if(twice){ModelStore.cancelled(cancelled::get);result=processor.convert(source,semitones);runs.put(result.timings());}
            }
            ModelStore.cancelled(cancelled::get);
            File raw=new File(getCacheDir(),"original.wav"),mix=new File(getCacheDir(),"converted.wav"),voice=new File(getCacheDir(),"voice.wav");
            float peak=1;
            for(float[] audio:new float[][]{source,result.mixed(),result.voice()})for(float value:audio)peak=Math.max(peak,Math.abs(value));
            float playbackGain=.98f/peak;
            // Same gain on A/B files: no hard clipping and no loudness advantage for the converted voice.
            for(float[] audio:new float[][]{source,result.mixed(),result.voice()})for(int i=0;i<audio.length;i++)audio[i]*=playbackGain;
            WaveFile.write(raw,source,44100);WaveFile.write(mix,result.mixed(),44100);WaveFile.write(voice,result.voice(),44100);
            JSONObject diagnostic=new JSONObject().put("appVersion",BuildConfig.VERSION_NAME).put("device",Build.MANUFACTURER+" "+Build.MODEL)
                    .put("android",Build.VERSION.RELEASE).put("abis",new JSONArray(Arrays.asList(Build.SUPPORTED_ABIS)))
                    .put("model",model.optString("name")).put("modelHash",model.getString("sourceHash"))
                    .put("runs",runs).put("playbackGain",playbackGain).put("nativeHeapMB",Debug.getNativeHeapAllocatedSize()/1024/1024)
                    .put("thermalStatus",((PowerManager)getSystemService(POWER_SERVICE)).getCurrentThermalStatus());
            String completedReport=diagnostic.toString(2);
            double seconds=result.timings().getDouble("totalSeconds"),rtf=seconds/5.5;
            ui(()->{
                if(cancelled.get())return;
                report=completedReport;
                originalFile=raw;mixedFile=mix;voiceFile=voice;
                metrics.setText(String.format(Locale.JAPAN,"5.5秒の音声 → 変換 %.1f秒\n処理時間 ÷ 音声時間: %.2f\n%s",seconds,rtf,
                        rtf<=1?"この短いテストでは再生時間内に変換できました。長時間の安定性は別途確認が必要です。":"再生に追いつかないため、先読みまたは事前変換が必要です。"));
                status.setText("変換できました。元音声と聴き比べてください。");
            });
        });
    }
    private void play(File file){
        if(file==null||busy)return;stopPlayback();
        try{
            AudioManager manager=(AudioManager)getSystemService(AUDIO_SERVICE);
            AudioAttributes attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
            focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes)
                    .setOnAudioFocusChangeListener(change->{if(change<0)stopPlayback();}).build();
            if(manager.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){status.setText("他の音声の再生が終わってから試してください。");return;}
            player=new MediaPlayer();player.setAudioAttributes(attributes);player.setDataSource(file.getPath());
            player.setOnCompletionListener(p->stopPlayback());player.setOnErrorListener((p,w,e)->{stopPlayback();status.setText("音声を再生できませんでした。");return true;});
            player.prepare();player.start();
        }catch(Exception error){stopPlayback();status.setText("音声を再生できませんでした。");}
    }
    private void stopPlayback(){
        if(player!=null){player.release();player=null;}
        if(focus!=null){((AudioManager)getSystemService(AUDIO_SERVICE)).abandonAudioFocusRequest(focus);focus=null;}
    }
    private void cancelWork(){
        cancelled.set(true);RvcEngine current=engine;if(current!=null)current.cancel();
        if(busy)status.setText("中止しています…");
    }
    @Override protected void onStop(){super.onStop();stopPlayback();if(busy)cancelWork();}
    @Override protected void onDestroy(){destroyed=true;cancelWork();worker.shutdown();super.onDestroy();}
}
