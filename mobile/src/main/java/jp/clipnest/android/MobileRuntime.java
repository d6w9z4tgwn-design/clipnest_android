package jp.clipnest.android;
import android.content.Context;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

public final class MobileRuntime {
    private static String url;
    public static synchronized String start(Context context)throws Exception{
        if(url!=null)return url;
        NativeTools.initialize(context);AndroidRvc.initialize(context);
        if(!Python.isStarted())Python.start(new AndroidPlatform(context));
        url=Python.getInstance().getModule("mobile_runtime").callAttr("start",context.getFilesDir().getPath()).toString();
        return url;
    }
}
