package jp.clipnest.android;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;

/** Bounded RIFF PCM16 / IEEE float32 reader. Internal audio is planar stereo. */
public final class WaveFile {
    public record Audio(float[] planar, int rate, int frames) {}
    private WaveFile() {}
    public static Audio read(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(64*1024*1024+1);
        if (bytes.length>64*1024*1024 || bytes.length<44) throw new IOException("WAVは64MBまでです。");
        ByteBuffer b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt()!=0x46464952 || b.getInt()<36 || b.getInt()!=0x45564157) throw new IOException("PCM WAVを選択してください。");
        int format=0, channels=0, rate=0, bits=0, offset=-1, size=0;
        while (b.remaining()>=8) {
            int tag=b.getInt(), count=b.getInt(), start=b.position();
            if (count<0 || count>b.remaining()) throw new IOException("WAVの長さが不正です。");
            if (tag==0x20746d66 && count>=16) {
                format=Short.toUnsignedInt(b.getShort()); channels=Short.toUnsignedInt(b.getShort()); rate=b.getInt();
                b.getInt(); b.getShort(); bits=Short.toUnsignedInt(b.getShort());
            } else if (tag==0x61746164) { offset=start; size=count; }
            long next=(long)start+count+(count&1);
            if (next>bytes.length) break;
            b.position((int)next);
        }
        if (offset<0 || channels<1 || channels>2 || rate<8000 || rate>192000 ||
                !((format==1&&bits==16)||(format==3&&bits==32)) || size%(channels*bits/8)!=0)
            throw new IOException("対応形式: モノラル／ステレオのPCM16・Float32 WAVです。");
        int frames=size/(channels*bits/8);
        if (frames<rate/5) throw new IOException("0.2秒以上の音声が必要です。");
        // Bound allocations to the engine's 5.5-second neural window.
        frames=Math.min(frames,rate*11/2);
        float[] planar=new float[frames*2];
        b.position(offset);
        for (int i=0; i<frames; i++) {
            float left=format==1?b.getShort()/32768f:b.getFloat();
            float right=channels==1?left:format==1?b.getShort()/32768f:b.getFloat();
            if (!Float.isFinite(left)||!Float.isFinite(right)) throw new IOException("音声に不正な値があります。");
            planar[i]=left; planar[frames+i]=right;
        }
        return new Audio(planar,rate,frames);
    }

    public static float[] at44100(Audio audio) {
        float[] out=new float[AudioDsp.CHUNK*2];
        for (int c=0; c<2; c++) {
            float[] mono=java.util.Arrays.copyOfRange(audio.planar,c*audio.frames,(c+1)*audio.frames);
            if (audio.rate!=44100) mono=AudioDsp.resample(mono,audio.rate,44100);
            System.arraycopy(mono,0,out,c*AudioDsp.CHUNK,Math.min(mono.length,AudioDsp.CHUNK));
        }
        return out;
    }

    public static void write(File path,float[] planar,int rate) throws IOException {
        AudioDsp.checkFinite(planar);
        int frames=planar.length/2;
        ByteBuffer b=ByteBuffer.allocate(44+frames*4).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36+frames*4).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
        b.putInt(16).putShort((short)1).putShort((short)2).putInt(rate).putInt(rate*4).putShort((short)4).putShort((short)16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(frames*4);
        for (int i=0;i<frames;i++) for (int c=0;c<2;c++) b.putShort((short)Math.round(Math.max(-1,Math.min(32767/32768.,planar[c*frames+i]))*32768));
        try (OutputStream output=new FileOutputStream(path)) { output.write(b.array()); }
    }
}
