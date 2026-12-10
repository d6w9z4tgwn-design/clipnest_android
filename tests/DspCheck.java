package jp.clipnest.android;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

public final class DspCheck {
    static float[] read(String path)throws IOException{
        byte[] bytes=Files.readAllBytes(Path.of(path));float[] out=new float[bytes.length/4];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out);return out;
    }
    static void write(String path,float[] values)throws IOException{
        ByteBuffer buffer=ByteBuffer.allocate(values.length*4).order(ByteOrder.LITTLE_ENDIAN);buffer.asFloatBuffer().put(values);Files.write(Path.of(path),buffer.array());
    }
    static void expect(boolean value,String label){if(!value)throw new AssertionError(label);}
    public static void main(String[] args)throws Exception{
        if(args.length>0){
            float[] input=read(args[1]),output;
            switch(args[0]){
                case "mdx-spectrum":output=AudioDsp.mdxSpectrum(input);break;
                case "mdx-inverse":output=AudioDsp.mdxInverse(input);break;
                case "mel":output=AudioDsp.mel(input,read(args[3]));break;
                case "resample":output=AudioDsp.resample(input,Integer.parseInt(args[3]),Integer.parseInt(args[4]));break;
                case "filter":
                    String[] strings=Files.readString(Path.of(args[3])).trim().split("\\s+");
                    double[] b=new double[6],a=new double[6],zi=new double[5];
                    for(int i=0;i<6;i++){b[i]=Double.parseDouble(strings[i]);a[i]=Double.parseDouble(strings[i+6]);}
                    for(int i=0;i<5;i++)zi[i]=Double.parseDouble(strings[i+12]);
                    output=AudioDsp.highpass(input,b,a,zi);break;
                default:throw new IllegalArgumentException(args[0]);
            }
            write(args[2],output);return;
        }
        double[] re=new double[1024],im=new double[1024];Random random=new Random(42);
        for(int i=0;i<re.length;i++)re[i]=random.nextDouble()*2-1;
        double[] original=re.clone();AudioDsp.fft(re,im,false);AudioDsp.fft(re,im,true);
        for(int i=0;i<re.length;i++)expect(Math.abs(re[i]-original[i])<1e-10,"FFT round trip");
        re=new double[AudioDsp.MDX_FFT];im=new double[AudioDsp.MDX_FFT];
        for(int i=0;i<re.length;i++)re[i]=random.nextDouble()*2-1;
        original=re.clone();AudioDsp.MdxFft plan=new AudioDsp.MdxFft();
        plan.transform(re,im,false);plan.transform(re,im,true);
        for(int i=0;i<re.length;i++)expect(Math.abs(re[i]-original[i])<1e-8,"MDX DFT round trip");
        float[] tone=new float[44100];for(int i=0;i<tone.length;i++)tone[i]=(float)Math.sin(2*Math.PI*220*i/44100);
        float[] down=AudioDsp.resample(tone,44100,16000);expect(down.length==16000,"Resample duration");
        double error=0;for(int i=100;i<15900;i++)error+=Math.pow(down[i]-Math.sin(2*Math.PI*220*i/16000),2);
        expect(Math.sqrt(error/15800)<1e-4,"Passband fidelity");
        expect(AudioDsp.context(new float[64000]).length==96320,"Fixed context");
        float[] salience=new float[608*360];for(int i=0;i<608;i++)salience[i*360+150]=1;
        float[] pitch=AudioDsp.pitch(salience,0),octave=AudioDsp.pitch(salience,12);
        expect(pitch.length==600&&Math.abs(octave[0]/pitch[0]-2)<1e-6,"Independent pitch shift");
        expect(AudioDsp.coarse(new float[]{0,50,1100,5000})[0]==1,"Unvoiced pitch");
        expect(AudioDsp.coarse(new float[]{0,50,1100,5000})[3]==255,"Bounded pitch");
        Path temp=Files.createTempFile("clipnest-wave-test-",".wav");
        try{
            float[] stereo=new float[88200];System.arraycopy(tone,0,stereo,0,tone.length);System.arraycopy(tone,0,stereo,44100,tone.length);
            WaveFile.write(temp.toFile(),stereo,44100);
            try(InputStream input=Files.newInputStream(temp)){
                WaveFile.Audio wave=WaveFile.read(input);expect(wave.frames()==44100&&wave.rate()==44100,"WAV duration");
                expect(Math.abs(wave.planar()[100]-tone[100])<.00004,"WAV PCM");
            }
        }finally{Files.delete(temp);}
        try{WaveFile.read(new ByteArrayInputStream(new byte[44]));throw new AssertionError("Invalid WAV accepted");}catch(IOException expected){}
        try{AudioDsp.checkFinite(new float[]{Float.NaN});throw new AssertionError("NaN accepted");}catch(IllegalArgumentException expected){}
        System.out.println("PASS: radix-2/mixed-radix FFT, resampling quality/duration, context, pitch, WAV round trip, malformed input");
    }
}
