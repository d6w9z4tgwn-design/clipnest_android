package jp.clipnest.android;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.util.zip.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class OfflineContractTest {
    @Test public void noInternetPermission(){
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(PackageManager.PERMISSION_DENIED,context.checkSelfPermission(Manifest.permission.INTERNET));
    }
    @Test public void rejectsZipTraversalBeforeWritingOutsideStage()throws Exception{
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream zip=new ZipOutputStream(bytes)){
            zip.putNextEntry(new ZipEntry("../escape-test.onnx"));zip.write(1);zip.closeEntry();
        }
        ModelStore store=new ModelStore(context);
        assertThrows(IOException.class,()->store.importPack(new ByteArrayInputStream(bytes.toByteArray()),()->false));
        assertFalse(new File(context.getFilesDir(),"escape-test.onnx").exists());
    }
}
