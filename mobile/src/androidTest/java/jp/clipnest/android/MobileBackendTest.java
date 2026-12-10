package jp.clipnest.android;
import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class MobileBackendTest {
    @Test public void nativeToolsRunOnAndroid()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        NativeTools.initialize(context);
        MobileRuntime.start(context); // Also test after Chaquopy changes the process environment.
        JSONObject paths=new JSONObject(NativeTools.paths());
        for(String name:new String[]{"python","ffmpeg","quickjs"}){
            JSONArray args=new JSONArray().put(paths.getString(name)).put(name.equals("python")?"--version":name.equals("ffmpeg")?"-version":"-e");
            if(name.equals("quickjs"))args.put("print(1+1)");
            JSONObject result=new JSONObject(NativeTools.execute(args.toString(),null,20,UUID.randomUUID().toString()));
            assertEquals(name+": "+result.getString("stderr"),0,result.getInt("returncode"));
        }
        JSONObject result=new JSONObject(NativeTools.execute(new JSONArray().put(paths.getString("python")).put(paths.getString("ytdlp")).put("--ffmpeg-location").put(paths.getString("ffmpeg")).put("--version").toString(),null,20,"version-test"));
        assertEquals(result.toString(),0,result.getInt("returncode"));
        assertTrue(result.getString("stdout").matches("(?s).*20[0-9]{2}.*"));
    }
    @Test public void fullBackendRequiresAuthenticationAndServesLibrary()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String bootstrap=MobileRuntime.start(context);
        HttpURLConnection login=(HttpURLConnection)new URL(bootstrap).openConnection();login.setInstanceFollowRedirects(false);
        assertEquals(302,login.getResponseCode());String cookie=login.getHeaderField("Set-Cookie").split(";")[0];login.disconnect();
        URL base=new URL(bootstrap);
        for(String path:new String[]{"/api/home","/api/history","/api/subscriptions","/api/modules","/api/settings","/api/status","/core/android.js","/core/android.css"}){
            HttpURLConnection request=(HttpURLConnection)new URL(base,path).openConnection();request.setRequestProperty("Cookie",cookie);
            assertEquals(path,200,request.getResponseCode());
            byte[] body=request.getInputStream().readAllBytes();
            if(path.equals("/api/modules"))assertFalse(new String(body,StandardCharsets.UTF_8).contains("voice-dubbing"));
            request.disconnect();
        }
        HttpURLConnection rvc=(HttpURLConnection)new URL(base,"/api/rvc/status").openConnection();rvc.setRequestProperty("Cookie",cookie);
        assertEquals(200,rvc.getResponseCode());
        JSONObject rvcStatus=new JSONObject(new String(rvc.getInputStream().readAllBytes(),StandardCharsets.UTF_8));
        assertTrue(rvcStatus.toString(),rvcStatus.getBoolean("available"));assertTrue(rvcStatus.getJSONArray("models").length()>0);
        assertEquals("fastest",rvcStatus.getString("defaultSeparationMode"));assertEquals(3,rvcStatus.getJSONArray("separationModes").length());rvc.disconnect();
        HttpURLConnection denied=(HttpURLConnection)new URL(base,"/api/history").openConnection();
        assertEquals(403,denied.getResponseCode());denied.disconnect();
    }
}
