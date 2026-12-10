package jp.clipnest.android;
import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.widget.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ModelImportActivity extends Activity {
    private final AtomicBoolean cancelled=new AtomicBoolean();
    private TextView status;private Button choose;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setPadding(40,100,40,40);
        status=new TextView(this);status.setText("Android用RVCモデルパック\n\n信頼できる配布元のClipNest用ZIPだけを選んでください。.pth/.indexの直接読み込みは未対応です。成功時に現在のモデルを置き換えます。");status.setTextSize(17);page.addView(status);
        choose=new Button(this);choose.setText("モデルパックを選ぶ");page.addView(choose);
        choose.setOnClickListener(v->{if(AndroidRvc.isBusy()){status.setText("変換の中止が完了してから再試行してください。");return;}
            new AlertDialog.Builder(this).setMessage("モデルの配布元と利用条件を確認しましたか？").setNegativeButton("キャンセル",null)
                .setPositiveButton("確認して選ぶ",(d,w)->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip"),1)).show();});
        setContentView(page);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(request!=1||result!=RESULT_OK||data==null)return;
        choose.setEnabled(false);status.setText("モデルを検証・取り込み中です。画面を開いたままお待ちください。");
        ExecutorService worker=Executors.newSingleThreadExecutor();worker.execute(()->{
            try(InputStream input=getContentResolver().openInputStream(data.getData())){
                AndroidRvc.modelChanged();ModelStore store=new ModelStore(this);store.recover();store.importPack(input,cancelled::get);
                runOnUiThread(()->status.setText("取り込みました。戻ってRVCの「環境・モデル一覧を再確認」を押してください。"));
            }catch(Exception error){runOnUiThread(()->status.setText("取り込めませんでした。Android用モデルパック・空き容量を確認してください。"));}
            finally{worker.shutdown();runOnUiThread(()->choose.setEnabled(true));}
        });
    }
    @Override protected void onDestroy(){cancelled.set(true);super.onDestroy();}
}
