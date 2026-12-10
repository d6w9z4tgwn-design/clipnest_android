package jp.clipnest.android;

import android.content.Context;
import org.json.*;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.zip.*;

/** Verified model bundles only. Never deserializes pickle, executes scripts, or fetches a URL. */
public final class ModelStore {
    static final Set<String> FILES=Set.of("manifest.json","mdx.onnx","features.onnx","pitch.onnx","voice.onnx","mel.bin");
    static final long MAX_BYTES=1100L*1024*1024;
    final Context context;
    public ModelStore(Context context) { this.context=context.getApplicationContext(); }
    public File active() { return new File(context.getFilesDir(),"models"); }

    public JSONObject verify(File directory,BooleanSupplier cancelled) throws Exception {
        File manifestFile=new File(directory,"manifest.json");
        if (!manifestFile.isFile()||manifestFile.length()>65536) throw new IOException("モデル情報がありません。Android用モデルパックが必要です。");
        JSONObject manifest=new JSONObject(new String(Files.readAllBytes(manifestFile.toPath()),StandardCharsets.UTF_8));
        if (manifest.getInt("schema")!=2 || manifest.getInt("inputSamples")!=242550 ||
                manifest.getInt("voiceInputSamples")!=96320 || manifest.getInt("featureFrames")!=600 ||
                !Set.of(32000,40000,48000).contains(manifest.getInt("sampleRate")))
            throw new IOException("対応していないモデルパックです。");
        JSONObject separator=manifest.getJSONObject("separator");
        if (!separator.getString("architecture").equals("MDX-Net") ||
                !separator.getString("model").equals("UVR-MDX-NET-Voc_FT") ||
                separator.getInt("nFft")!=7680 || separator.getInt("hopLength")!=1024 ||
                separator.getInt("dimF")!=3072 || separator.getInt("frames")!=256 ||
                separator.getInt("chunkSamples")!=261120 || separator.getInt("cropStart")!=9285 ||
                Math.abs(separator.getDouble("compensate")-1.021)>1e-9)
            throw new IOException("対応していないMDX-Netモデルです。");
        JSONObject expected=manifest.getJSONObject("files");
        if (expected.length()!=5) throw new IOException("モデルファイルの一覧が不正です。");
        long total=0;
        for (String name: FILES) {
            if (name.equals("manifest.json")) continue;
            File file=new File(directory,name);
            JSONObject entry=expected.getJSONObject(name);
            long size=entry.getLong("bytes");
            if (size<1||size>600L*1024*1024||!file.isFile()||file.length()!=size||(total+=size)>MAX_BYTES)
                throw new IOException("モデルが不足しているか、サイズが不正です: "+name);
            if (!hash(file,cancelled).equals(entry.getString("sha256"))) throw new IOException("モデルの検証に失敗しました: "+name);
        }
        JSONObject hp=manifest.getJSONObject("highpass");
        for (String key: new String[]{"a","b","zi"}) {
            JSONArray array=hp.getJSONArray(key);
            if (array.length()!=(key.equals("zi")?5:6)) throw new IOException("フィルター情報が不正です。");
            for (int i=0;i<array.length();i++) if (!Double.isFinite(array.getDouble(i))||Math.abs(array.getDouble(i))>32)
                throw new IOException("フィルター係数が不正です。");
        }
        return manifest;
    }

    public JSONObject prepare(BooleanSupplier cancelled) throws Exception {
        if (active().isDirectory()) {
            try { return verify(active(),cancelled); }
            catch (IOException | JSONException outdated) {
                // A bundled schema upgrade replaces only the private model directory;
                // app history/settings live elsewhere and remain untouched.
            }
        }
        File stage=Files.createTempDirectory(context.getFilesDir().toPath(),"model-stage-").toFile();
        try {
            ensureSpace();
            for (String name: FILES) try (InputStream input=context.getAssets().open("models/"+name)) {
                copy(input,new File(stage,name),name.equals("manifest.json")?65536:600L*1024*1024,cancelled);
            }
            JSONObject info=verify(stage,cancelled); promote(stage); return info;
        } finally { deleteStage(stage); }
    }

    public JSONObject importPack(InputStream input,BooleanSupplier cancelled) throws Exception {
        File stage=Files.createTempDirectory(context.getFilesDir().toPath(),"model-stage-").toFile();
        try (ZipInputStream zip=new ZipInputStream(input)) {
            ensureSpace();
            Set<String> seen=new HashSet<>(); long total=0;
            for (ZipEntry entry; (entry=zip.getNextEntry())!=null;) {
                String name=entry.getName();
                // Flat, exact allowlist rejects traversal, absolute paths, directories and duplicates.
                if (entry.isDirectory()||!FILES.contains(name)||!seen.add(name)) throw new IOException("不正なモデルパックです。");
                total+=copy(zip,new File(stage,name),name.equals("manifest.json")?65536:600L*1024*1024,cancelled);
                if (total>MAX_BYTES) throw new IOException("モデルパックが大きすぎます。");
            }
            if (!seen.equals(FILES)) throw new IOException("モデルパックのファイルが不足しています。");
            JSONObject info=verify(stage,cancelled); promote(stage); return info;
        } finally { deleteStage(stage); }
    }

    private void ensureSpace() throws IOException {
        if (context.getFilesDir().getUsableSpace()<MAX_BYTES+128L*1024*1024) throw new IOException("空き容量を1.3GB以上確保してください。");
    }
    private void promote(File stage) throws IOException {
        // Existing registration survives a failed import. Work is serialized by the UI executor.
        File previous=new File(context.getFilesDir(),"models-previous");
        if (previous.exists()) throw new IOException("前回のモデルを確認するため、アプリを再起動してください。");
        if (active().exists()) Files.move(active().toPath(),previous.toPath());
        try { Files.move(stage.toPath(),active().toPath()); }
        catch (IOException error) {
            if (previous.exists()) Files.move(previous.toPath(),active().toPath());
            throw error;
        }
        deleteStage(previous);
    }
    public void recover() throws IOException {
        File previous=new File(context.getFilesDir(),"models-previous");
        if (!active().exists()&&previous.exists()) Files.move(previous.toPath(),active().toPath());
        else if (active().exists()&&previous.exists()) deleteStage(previous);
    }
    static void cancelled(BooleanSupplier flag) throws InterruptedIOException {
        if (flag.getAsBoolean()||Thread.currentThread().isInterrupted()) throw new InterruptedIOException("中止しました。");
    }
    static long copy(InputStream input,File target,long max,BooleanSupplier flag) throws IOException {
        long count=0; byte[] buffer=new byte[65536];
        try (OutputStream output=new FileOutputStream(target)) {
            for (int n;(n=input.read(buffer))!=-1;) {
                cancelled(flag); if ((count+=n)>max) throw new IOException("ファイルサイズが上限を超えています。");
                output.write(buffer,0,n);
            }
        }
        return count;
    }
    static String hash(File file,BooleanSupplier flag) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256"); byte[] buffer=new byte[65536];
        try (InputStream input=new FileInputStream(file)) {
            for (int n;(n=input.read(buffer))!=-1;) { cancelled(flag); digest.update(buffer,0,n); }
        }
        StringBuilder out=new StringBuilder();
        for (byte b:digest.digest()) out.append(String.format(Locale.ROOT,"%02x",b&255));
        return out.toString();
    }
    static void deleteStage(File stage) throws IOException {
        if (!stage.exists()) return;
        // Only our flat staging/previous directories; never follows symlinks or arbitrary trees.
        File[] children=stage.listFiles();
        if (children!=null) for (File file:children) Files.delete(file.toPath());
        Files.delete(stage.toPath());
    }
    public float[] melBank() throws IOException {
        byte[] bytes=Files.readAllBytes(new File(active(),"mel.bin").toPath());
        if (bytes.length!=128*513*4) throw new IOException("Melデータが不正です。");
        float[] values=new float[128*513]; ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(values);
        AudioDsp.checkFinite(values); return values;
    }
}
