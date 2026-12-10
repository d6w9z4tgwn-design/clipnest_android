package jp.clipnest.android;

import android.app.Activity;
import android.content.Context;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import static org.junit.Assert.*;

/** Exercises the same prepare, convert, playback and cancel controls used on the phone. */
@RunWith(AndroidJUnit4.class)
public final class MainActivityFlowTest {
    private static TextView find(View view,String text){
        if(view instanceof TextView label&&text.contentEquals(label.getText()))return label;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            TextView found=find(group.getChildAt(i),text);if(found!=null)return found;
        }
        return null;
    }
    private static TextView control(Activity activity,String text){
        TextView found=find(activity.findViewById(android.R.id.content),text);
        assertNotNull("Missing control: "+text,found);return found;
    }
    private static void await(ActivityScenario<MainActivity> scenario,String description,Predicate<MainActivity> condition){
        long end=SystemClock.uptimeMillis()+120000;
        AtomicBoolean ready=new AtomicBoolean();
        do{
            scenario.onActivity(activity->ready.set(condition.test(activity)));
            if(ready.get())return;
            SystemClock.sleep(100);
        }while(SystemClock.uptimeMillis()<end);
        fail("Timed out: "+description);
    }
    @Test public void preparesConvertsPlaysAndCancelsFromScreen()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String[] assets=context.getAssets().list("models");
        Assume.assumeTrue("Build with -PpersonalModels=true",assets!=null&&assets.length>=6);
        AudioManager audio=(AudioManager)context.getSystemService(Context.AUDIO_SERVICE);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            scenario.onActivity(activity->{
                assertFalse(control(activity,"声を変えて計測").isEnabled());
                assertFalse(control(activity,"診断結果を保存").isEnabled());
                control(activity,"内蔵モデルを準備").performClick();
            });
            await(scenario,"Model preparation",activity->control(activity,"声を変えて計測").isEnabled());
            scenario.onActivity(activity->{
                ((CheckBox)control(activity,"2回計測する（初回／モデル読込後の比較）")).setChecked(true);
                control(activity,"声を変えて計測").performClick();
                assertFalse(control(activity,"声を変えて計測").isEnabled());
            });
            await(scenario,"Two conversions",activity->control(activity,"診断結果を保存").isEnabled());
            for(String name:new String[]{"original.wav","converted.wav","voice.wav"}){
                try(MediaMetadataRetriever metadata=new MediaMetadataRetriever()){
                    metadata.setDataSource(new File(context.getCacheDir(),name).getPath());
                    assertEquals("5500",metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                }
            }
            for(String label:new String[]{"元の音声を再生","変換後を再生（BGMあり）","変換した声だけ再生"}){
                scenario.onActivity(activity->control(activity,label).performClick());
                await(scenario,"Playback: "+label,activity->audio.isMusicActive());
                scenario.onActivity(activity->control(activity,"再生を止める").performClick());
                await(scenario,"Playback stopped",activity->!audio.isMusicActive());
            }
            scenario.onActivity(activity->{
                control(activity,"声を変えて計測").performClick();
                control(activity,"変換を中止").performClick();
            });
            await(scenario,"Cancelled conversion",activity->control(activity,"声を変えて計測").isEnabled());
            scenario.onActivity(activity->{
                assertNotNull(find(activity.findViewById(android.R.id.content),"中止しました。"));
                assertFalse(control(activity,"元の音声を再生").isEnabled());
                assertFalse(control(activity,"診断結果を保存").isEnabled());
            });
        }
    }
}
