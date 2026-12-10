package jp.clipnest.android;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.util.concurrent.*;

/** Trusted bundled ClipNest UI backed by an in-process, authenticated loopback server. */
public final class MobileActivity extends Activity {
    private WebView web;
    private FrameLayout root;
    private String origin;
    private ValueCallback<Uri[]> files;
    private View fullScreen;
    private WebChromeClient.CustomViewCallback fullScreenCallback;
    private boolean destroyed;
    private java.io.File exportFile;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        root=new FrameLayout(this);root.setBackgroundColor(0xff101116);setContentView(root);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.ime());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return insets;
        });
        TextView loading=new TextView(this);loading.setText("ClipNestを準備しています…\n初回は内蔵ツールを展開します。");
        loading.setTextColor(0xffeeeeee);loading.setTextSize(18);loading.setGravity(Gravity.CENTER);root.addView(loading);
        ExecutorService init=Executors.newSingleThreadExecutor();
        init.execute(()->{
            try{String url=MobileRuntime.start(getApplicationContext());runOnUiThread(()->{if(!destroyed)open(url);});}
            catch(Exception error){android.util.Log.e("ClipNestMobile","Startup failed",error);
                runOnUiThread(()->loading.setText("ClipNestを起動できませんでした。\n空き容量を確認してアプリを開き直してください。"));}
            finally{init.shutdown();}
        });
    }
    private boolean own(Uri uri){return origin!=null&&uri!=null&&(uri.getScheme()+"://"+uri.getAuthority()).equals(origin);}
    private void open(String url){
        Uri uri=Uri.parse(url);origin=uri.getScheme()+"://"+uri.getAuthority();
        web=new WebView(this);WebView.setWebContentsDebuggingEnabled(jp.clipnest.android.mobile.BuildConfig.DEBUG);
        WebSettings settings=web.getSettings();settings.setJavaScriptEnabled(true);settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.setBackgroundColor(0xff101116);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){
                if(!request.isForMainFrame())return false;
                Uri target=request.getUrl();
                if(own(target)){
                    if("/android/models".equals(target.getPath())){AndroidRvc.cancelActive();startActivity(new Intent(MobileActivity.this,ModelImportActivity.class));return true;}
                    if(target.getPath()!=null&&target.getPath().startsWith("/android/export/")){
                        try{
                            String path=com.chaquo.python.Python.getInstance().getModule("mobile_runtime").callAttr("export_path",target.getLastPathSegment()).toString();
                            exportFile=new java.io.File(path);
                            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("application/json").putExtra(Intent.EXTRA_TITLE,"clipnest-export.json"),42);
                        }catch(Exception error){Toast.makeText(MobileActivity.this,"保存データを準備できませんでした。",Toast.LENGTH_LONG).show();}
                        return true;
                    }
                    return false;
                }
                if("https".equals(target.getScheme())&&request.hasGesture()){
                    try{startActivity(new Intent(Intent.ACTION_VIEW,target));}catch(ActivityNotFoundException ignored){}
                }
                return true;
            }
            @Override public void onReceivedError(WebView view,WebResourceRequest request,WebResourceError error){
                if(request.isForMainFrame())Toast.makeText(MobileActivity.this,"画面を読み込めませんでした。アプリを開き直してください。",Toast.LENGTH_LONG).show();
            }
        });
        web.setWebChromeClient(new WebChromeClient(){
            @Override public boolean onConsoleMessage(ConsoleMessage message){
                if(message.messageLevel()==ConsoleMessage.MessageLevel.ERROR)android.util.Log.w("ClipNestWeb","UI error at line "+message.lineNumber()+": "+message.message());return true;
            }
            @Override public boolean onJsAlert(WebView view,String url,String message,JsResult result){
                if(!own(Uri.parse(url))){result.cancel();return true;}
                new AlertDialog.Builder(MobileActivity.this).setMessage(message).setPositiveButton("OK",(d,w)->result.confirm()).setOnCancelListener(d->result.cancel()).show();return true;
            }
            @Override public boolean onJsConfirm(WebView view,String url,String message,JsResult result){
                if(!own(Uri.parse(url))){result.cancel();return true;}
                new AlertDialog.Builder(MobileActivity.this).setMessage(message).setPositiveButton("OK",(d,w)->result.confirm()).setNegativeButton("キャンセル",(d,w)->result.cancel()).setOnCancelListener(d->result.cancel()).show();return true;
            }
            @Override public boolean onShowFileChooser(WebView view,ValueCallback<Uri[]> callback,FileChooserParams params){
                if(!own(Uri.parse(view.getUrl())))return false;
                if(files!=null)files.onReceiveValue(null);files=callback;
                Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                try{startActivityForResult(intent,41);}catch(ActivityNotFoundException error){files.onReceiveValue(null);files=null;}
                return true;
            }
            @Override public void onPermissionRequest(PermissionRequest request){request.deny();}
            @Override public void onShowCustomView(View view,CustomViewCallback callback){
                if(fullScreen!=null){callback.onCustomViewHidden();return;}
                fullScreen=view;fullScreenCallback=callback;root.addView(view,new FrameLayout.LayoutParams(-1,-1));web.setVisibility(View.GONE);
            }
            @Override public void onHideCustomView(){exitFullscreen();}
        });
        root.removeAllViews();root.addView(web,new FrameLayout.LayoutParams(-1,-1));web.loadUrl(url);
    }
    private void exitFullscreen(){if(fullScreen!=null){root.removeView(fullScreen);fullScreen=null;web.setVisibility(View.VISIBLE);fullScreenCallback.onCustomViewHidden();fullScreenCallback=null;}}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(request==41&&files!=null){files.onReceiveValue(result==RESULT_OK&&data!=null?new Uri[]{data.getData()}:null);files=null;}
        if(request==42&&result==RESULT_OK&&data!=null&&exportFile!=null){
            try(java.io.OutputStream output=getContentResolver().openOutputStream(data.getData(),"w")){
                if(output==null)throw new java.io.IOException("保存先がありません。");java.nio.file.Files.copy(exportFile.toPath(),output);
                Toast.makeText(this,"保存しました。",Toast.LENGTH_SHORT).show();
            }catch(Exception error){Toast.makeText(this,"保存できませんでした。空き容量を確認してください。",Toast.LENGTH_LONG).show();}
            exportFile=null;
        }
    }
    @Override public void onBackPressed(){
        if(fullScreen!=null){exitFullscreen();return;}
        if(web==null){super.onBackPressed();return;}
        web.evaluateJavascript("(()=>{const d=[...document.querySelectorAll('dialog[open]')].pop();if(d){d.close();return true;}return false;})()",value->{
            if(!"true".equals(value)){if(web.canGoBack())web.goBack();else moveTaskToBack(true);}
        });
    }
    @Override protected void onStop(){
        super.onStop();AndroidRvc.cancelActive();
        if(web!=null)web.evaluateJavascript("document.querySelector('#audio')?.pause()",null);
    }
    @Override protected void onDestroy(){destroyed=true;if(files!=null)files.onReceiveValue(null);if(web!=null){web.stopLoading();web.destroy();}super.onDestroy();}
}
