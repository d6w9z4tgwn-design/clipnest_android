package jp.clipnest.android;

import org.junit.Test;
import static org.junit.Assert.*;

public final class AudioDspTest {
    @Test public void preservesResampledDuration(){
        assertEquals(16000,AudioDsp.resample(new float[44100],44100,16000).length);
        assertEquals(176400,AudioDsp.resample(new float[160000],40000,44100).length);
    }
    @Test public void rejectsNonFinite(){
        assertThrows(IllegalArgumentException.class,()->AudioDsp.checkFinite(new float[]{Float.NaN}));
    }
    @Test public void silencePitchIsUnvoiced(){
        for(float value:AudioDsp.pitch(new float[608*360],0))assertEquals(0,value,0);
    }
    @Test public void fftRoundTrip(){
        double[] re={0,1,0,-1,0,1,0,-1},im=new double[8],expected=re.clone();
        AudioDsp.fft(re,im,false);AudioDsp.fft(re,im,true);assertArrayEquals(expected,re,1e-10);
    }
    @Test public void fastVocalReturnsFiniteCentredStereo(){
        float[] input=new float[AudioDsp.CHUNK*2];
        for(int i=0;i<AudioDsp.CHUNK;i++){
            float centre=(float)(.3*Math.sin(2*Math.PI*220*i/AudioDsp.RATE));
            float side=(float)(.2*Math.sin(2*Math.PI*880*i/AudioDsp.RATE));
            input[i]=centre+side;input[AudioDsp.CHUNK+i]=centre-side;
        }
        float[] vocal=AudioDsp.fastVocal(input);
        assertEquals(input.length,vocal.length);AudioDsp.checkFinite(vocal);
        assertArrayEquals(java.util.Arrays.copyOfRange(vocal,0,AudioDsp.CHUNK),
                java.util.Arrays.copyOfRange(vocal,AudioDsp.CHUNK,vocal.length),1e-6f);
    }
    @Test public void fastPitchTracksSpeechRangeAndSemitones(){
        float[] tone=new float[96320];
        for(int i=0;i<tone.length;i++)tone[i]=(float)(.25*Math.sin(2*Math.PI*220*i/16000));
        float base=AudioDsp.fastPitch(tone,0)[300],octave=AudioDsp.fastPitch(tone,12)[300];
        assertEquals(220,base,12);assertEquals(base*2,octave,18);
    }
}
