package jp.clipnest.android;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/** Dependency-free reference DSP. Tensor layout matches export_mobile.py. */
public final class AudioDsp {
    private AudioDsp() {}
    // The fixed neural windows cover about six seconds. Keeping 0.21 s of MDX
    // edge padding and 0.25 s of RVC context lets one inference yield 5.5 s
    // instead of discarding two seconds on every legacy four-second block.
    public static final int RATE = 44100, CHUNK = RATE * 11 / 2;
    public static final int MDX_FFT = 7680, MDX_HOP = 1024, MDX_BINS = 3072,
            MDX_FRAMES = 256, MDX_SAMPLES = MDX_HOP * (MDX_FRAMES - 1),
            MDX_CROP = (MDX_SAMPLES - CHUNK) / 2;
    static final int FAST_FFT=2048,FAST_HOP=512,FAST_FRAMES=1+(CHUNK+FAST_HOP-1)/FAST_HOP;
    static final double[] MDX_WINDOW=window(MDX_FFT),MEL_WINDOW=window(1024),MDX_NORM=mdxNorm();
    static final double[] FAST_WINDOW=window(FAST_FFT),FAST_NORM=fastNorm();

    static int reflect(int i, int n) {
        if (n < 2) return 0;
        int period = 2 * (n - 1);
        int k = Math.floorMod(i, period);
        return k < n ? k : period - k;
    }

    /** Radix-2 FFT, inverse includes 1/N. */
    public static void fft(double[] re, double[] im, boolean inverse) {
        int n = re.length;
        if (im.length != n || n < 2 || (n & (n - 1)) != 0) throw new IllegalArgumentException("FFT size");
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int size = 2; size <= n; size *= 2) {
            double angle = (inverse ? 2 : -2) * Math.PI / size;
            double wr = Math.cos(angle), wi = Math.sin(angle);
            for (int start = 0; start < n; start += size) {
                double ur = 1, ui = 0;
                for (int k = 0; k < size / 2; k++) {
                    int a = start + k, b = a + size / 2;
                    double vr = re[b] * ur - im[b] * ui, vi = re[b] * ui + im[b] * ur;
                    re[b] = re[a] - vr; im[b] = im[a] - vi;
                    re[a] += vr; im[a] += vi;
                    double next = ur * wr - ui * wi;
                    ui = ur * wi + ui * wr; ur = next;
                }
            }
        }
        if (inverse) for (int i = 0; i < n; i++) { re[i] /= n; im[i] /= n; }
    }

    static double hann(int i, int size) { return .5 - .5 * Math.cos(2 * Math.PI * i / size); }
    static double[] window(int size) {
        double[] values=new double[size]; for (int i=0;i<size;i++) values[i]=hann(i,size); return values;
    }
    static double[] mdxNorm() {
        double[] values=new double[MDX_SAMPLES];
        for (int t=0;t<MDX_FRAMES;t++) for (int i=0;i<MDX_FFT;i++) {
            int p=t*MDX_HOP-MDX_FFT/2+i;
            if (p>=0&&p<MDX_SAMPLES) values[p]+=MDX_WINDOW[i]*MDX_WINDOW[i];
        }
        return values;
    }
    static double[] fastNorm() {
        double[] values=new double[CHUNK];
        for(int frame=0;frame<FAST_FRAMES;frame++)for(int i=0;i<FAST_FFT;i++){
            int p=frame*FAST_HOP-FAST_FFT/2+i;
            if(p>=0&&p<CHUNK)values[p]+=FAST_WINDOW[i]*FAST_WINDOW[i];
        }
        return values;
    }

    /** Fixed mixed-radix 15×512 FFT for MDX-Net; avoids Bluestein's two 16384-point FFTs. */
    static final class MdxFft {
        static final int RADIX=15, POWER=512;
        final double[] smallRe=new double[RADIX*RADIX],smallIm=new double[RADIX*RADIX];
        final double[] twiddleRe=new double[MDX_FFT],twiddleIm=new double[MDX_FFT];
        final double[] stageRe=new double[MDX_FFT],stageIm=new double[MDX_FFT];
        final double[] rowRe=new double[POWER],rowIm=new double[POWER];
        MdxFft() {
            for (int k=0;k<RADIX;k++) for (int j=0;j<RADIX;j++) {
                double angle=-2*Math.PI*j*k/RADIX;
                smallRe[k*RADIX+j]=Math.cos(angle); smallIm[k*RADIX+j]=Math.sin(angle);
            }
            for (int k=0;k<RADIX;k++) for (int j=0;j<POWER;j++) {
                double angle=-2*Math.PI*j*k/MDX_FFT;
                twiddleRe[k*POWER+j]=Math.cos(angle); twiddleIm[k*POWER+j]=Math.sin(angle);
            }
        }
        void transform(double[] re,double[] im,boolean inverse) {
            if (re.length!=MDX_FFT||im.length!=MDX_FFT) throw new IllegalArgumentException("MDX DFT size");
            if (inverse) for (int i=0;i<MDX_FFT;i++) im[i]=-im[i];
            for (int j=0;j<POWER;j++) for (int k=0;k<RADIX;k++) {
                double sr=0,si=0;
                for (int q=0;q<RADIX;q++) {
                    int p=j+POWER*q,m=k*RADIX+q;
                    sr+=re[p]*smallRe[m]-im[p]*smallIm[m];
                    si+=re[p]*smallIm[m]+im[p]*smallRe[m];
                }
                int p=k*POWER+j;
                stageRe[p]=sr*twiddleRe[p]-si*twiddleIm[p];
                stageIm[p]=sr*twiddleIm[p]+si*twiddleRe[p];
            }
            for (int k=0;k<RADIX;k++) {
                int offset=k*POWER;
                System.arraycopy(stageRe,offset,rowRe,0,POWER);
                System.arraycopy(stageIm,offset,rowIm,0,POWER);
                fft(rowRe,rowIm,false);
                for (int j=0;j<POWER;j++) {
                    int p=k+RADIX*j;
                    re[p]=rowRe[j]; im[p]=rowIm[j];
                }
            }
            if (inverse) for (int i=0;i<MDX_FFT;i++) { re[i]/=MDX_FFT; im[i]=-im[i]/MDX_FFT; }
        }
    }
    private static final ThreadLocal<MdxFft> MDX_PLAN=ThreadLocal.withInitial(MdxFft::new);

    /** MDX-Net input layout: left real/imag, right real/imag, frequency-major. */
    public static float[] mdxSpectrum(float[] channels) {
        if (channels.length!=2*CHUNK) throw new IllegalArgumentException("Stereo required");
        float[] padded=new float[2*MDX_SAMPLES];
        for (int c=0;c<2;c++) for (int i=0;i<MDX_SAMPLES;i++)
            padded[c*MDX_SAMPLES+i]=channels[c*CHUNK+reflect(i-MDX_CROP,CHUNK)];
        float[] out=new float[4*MDX_BINS*MDX_FRAMES];
        double[] re=new double[MDX_FFT],im=new double[MDX_FFT];
        MdxFft plan=MDX_PLAN.get();
        for (int c=0;c<2;c++) for (int t=0;t<MDX_FRAMES;t++) {
            for (int i=0;i<MDX_FFT;i++)
                re[i]=padded[c*MDX_SAMPLES+reflect(t*MDX_HOP-MDX_FFT/2+i,MDX_SAMPLES)]*MDX_WINDOW[i];
            Arrays.fill(im,0); plan.transform(re,im,false);
            for (int f=0;f<MDX_BINS;f++) {
                out[((c*2)*MDX_BINS+f)*MDX_FRAMES+t]=(float)re[f];
                out[((c*2+1)*MDX_BINS+f)*MDX_FRAMES+t]=(float)im[f];
            }
        }
        return out;
    }

    /** Inverse of the fixed MDX-Net spectral contract, cropped to the 5.5-second RVC block. */
    public static float[] mdxInverse(float[] spec) {
        if (spec.length!=4*MDX_BINS*MDX_FRAMES) throw new IllegalArgumentException("MDX spectrum size");
        float[] result=new float[2*CHUNK];
        double[] re=new double[MDX_FFT],im=new double[MDX_FFT];
        MdxFft plan=MDX_PLAN.get();
        for (int c=0;c<2;c++) {
            double[] accum=new double[MDX_SAMPLES];
            for (int t=0;t<MDX_FRAMES;t++) {
                Arrays.fill(re,0); Arrays.fill(im,0);
                for (int f=0;f<MDX_BINS;f++) {
                    re[f]=spec[((c*2)*MDX_BINS+f)*MDX_FRAMES+t];
                    im[f]=spec[((c*2+1)*MDX_BINS+f)*MDX_FRAMES+t];
                    if (f>0) { re[MDX_FFT-f]=re[f]; im[MDX_FFT-f]=-im[f]; }
                }
                plan.transform(re,im,true);
                for (int i=0;i<MDX_FFT;i++) {
                    int p=t*MDX_HOP-MDX_FFT/2+i;
                    if (p>=0&&p<MDX_SAMPLES) accum[p]+=re[i]*MDX_WINDOW[i];
                }
            }
            for (int i=0;i<CHUNK;i++)
                result[c*CHUNK+i]=(float)(accum[i+MDX_CROP]/Math.max(1e-12,MDX_NORM[i+MDX_CROP]));
        }
        return result;
    }

    /**
     * Lightweight centre-vocal extractor for the optional speed mode.
     *
     * This deliberately trades separation accuracy for latency: a short STFT
     * keeps bins which are coherent between left and right and rejects strong
     * side information. Unlike a plain L+R centre channel it avoids sending as
     * much wide stereo accompaniment into ContentVec/RVC.
     */
    public static float[] fastVocal(float[] channels) {
        if (channels.length!=2*CHUNK) throw new IllegalArgumentException("Stereo required");
        double[] accum=new double[CHUNK];
        double[] leftRe=new double[FAST_FFT],leftIm=new double[FAST_FFT],rightRe=new double[FAST_FFT],rightIm=new double[FAST_FFT];
        for (int frame=0;frame<FAST_FRAMES;frame++) {
            int center=frame*FAST_HOP;
            for (int i=0;i<FAST_FFT;i++) {
                int p=reflect(center-FAST_FFT/2+i,CHUNK); double w=FAST_WINDOW[i];
                leftRe[i]=channels[p]*w; rightRe[i]=channels[CHUNK+p]*w;
                leftIm[i]=0; rightIm[i]=0;
            }
            fft(leftRe,leftIm,false);fft(rightRe,rightIm,false);
            for (int bin=0;bin<=FAST_FFT/2;bin++) {
                double mr=(leftRe[bin]+rightRe[bin])*.5,mi=(leftIm[bin]+rightIm[bin])*.5;
                double sr=(leftRe[bin]-rightRe[bin])*.5,si=(leftIm[bin]-rightIm[bin])*.5;
                double mid=Math.hypot(mr,mi),side=Math.hypot(sr,si);
                double coherence=mid/(mid+side+1e-12);
                double mask=Math.max(.08,Math.min(1.,(coherence-.48)/.42));
                double hz=bin*RATE/(double)FAST_FFT;
                double band=hz<70||hz>14000?0:hz<140?((hz-70)/70):hz>10000?((14000-hz)/4000):1;
                leftRe[bin]=mr*mask*band;leftIm[bin]=mi*mask*band;
                if(bin>0&&bin<FAST_FFT/2){leftRe[FAST_FFT-bin]=leftRe[bin];leftIm[FAST_FFT-bin]=-leftIm[bin];}
            }
            fft(leftRe,leftIm,true);
            for (int i=0;i<FAST_FFT;i++) {
                int p=center-FAST_FFT/2+i;
                if(p>=0&&p<CHUNK){double w=FAST_WINDOW[i];accum[p]+=leftRe[i]*w;}
            }
        }
        float[] result=new float[2*CHUNK];
        for(int i=0;i<CHUNK;i++){
            float value=(float)(accum[i]/Math.max(1e-9,FAST_NORM[i]));
            result[i]=value;result[CHUNK+i]=value;
        }
        checkFinite(result);return result;
    }

    /** Band-limited windowed-sinc resampling, no playback-speed/duration scaling. */
    public static float[] resample(float[] input, int sourceRate, int targetRate) {
        if (input.length == 0 || sourceRate < 1 || targetRate < 1) throw new IllegalArgumentException("Sample rate");
        int size = (int)Math.round(input.length * (double)targetRate / sourceRate);
        float[] output = new float[size];
        Resampler plan=RESAMPLERS.computeIfAbsent(((long)sourceRate<<32)|(targetRate&0xffffffffL),
                ignored->new Resampler(sourceRate,targetRate));
        for (int i = 0; i < size; i++) {
            long numerator=(long)i*sourceRate;
            int center=(int)(numerator/targetRate),phase=(int)((numerator%targetRate)/plan.gcd);
            double sum=0; double[] weights=plan.weights[phase];
            for (int j=0;j<weights.length;j++) sum+=input[reflect(center+plan.first+j,input.length)]*weights[j];
            output[i]=(float)sum;
        }
        return output;
    }

    static final ConcurrentHashMap<Long,Resampler> RESAMPLERS=new ConcurrentHashMap<>();
    static final class Resampler {
        final int gcd,first; final double[][] weights;
        Resampler(int sourceRate,int targetRate) {
            gcd=gcd(sourceRate,targetRate);
            int phases=targetRate/gcd;
            double cutoff=Math.min(1.,targetRate/(double)sourceRate)*.94;
            int radius=(int)Math.ceil(32/cutoff); first=-radius+1;
            weights=new double[phases][radius*2];
            for (int phase=0;phase<phases;phase++) {
                double fraction=phase/(double)phases,total=0;
                for (int j=0;j<weights[phase].length;j++) {
                    double d=fraction-(first+j),x=d*cutoff;
                    double sinc=Math.abs(x)<1e-12?1:Math.sin(Math.PI*x)/(Math.PI*x);
                    double value=cutoff*sinc*(.42+.5*Math.cos(Math.PI*d/radius)+.08*Math.cos(2*Math.PI*d/radius));
                    weights[phase][j]=value; total+=value;
                }
                for (int j=0;j<weights[phase].length;j++) weights[phase][j]/=total;
            }
        }
        static int gcd(int a,int b) { while (b!=0) { int value=a%b;a=b;b=value; } return a; }
    }

    public static float[] highpass(float[] signal, double[] b, double[] a, double[] zi) {
        int edge = 3 * Math.max(a.length, b.length);
        if (a.length != b.length || zi.length != a.length-1 || signal.length <= edge) throw new IllegalArgumentException("Filter shape");
        double[] x = new double[signal.length + edge * 2];
        for (int i = 0; i < edge; i++) {
            x[i] = 2 * (double)signal[0] - signal[edge-i];
            x[x.length-1-i] = 2 * (double)signal[signal.length-1] - signal[signal.length-1-edge+i];
        }
        for (int i = 0; i < signal.length; i++) x[i+edge] = signal[i];
        filter(x, b, a, zi); reverse(x); filter(x, b, a, zi); reverse(x);
        float[] out = new float[signal.length];
        for (int i = 0; i < out.length; i++) out[i] = (float)x[i+edge];
        return out;
    }

    private static void reverse(double[] x) {
        for (int i = 0; i < x.length/2; i++) { double v=x[i]; x[i]=x[x.length-1-i]; x[x.length-1-i]=v; }
    }

    private static void filter(double[] x, double[] b, double[] a, double[] zi) {
        double[] state = zi.clone();
        for (int i = 0; i < state.length; i++) state[i] *= x[0];
        for (int i = 0; i < x.length; i++) {
            double v = x[i], y = b[0]*v + state[0];
            for (int j = 0; j < state.length-1; j++) state[j]=state[j+1]+b[j+1]*v-a[j+1]*y;
            state[state.length-1]=b[b.length-1]*v-a[a.length-1]*y;
            x[i]=y;
        }
    }

    public static float[] context(float[] signal) {
        float[] out = new float[96320];
        int side=(out.length-signal.length)/2;
        if(side<0)throw new IllegalArgumentException("Context contract");
        for (int i = 0; i < out.length; i++) out[i]=signal[reflect(i-side, signal.length)];
        return out;
    }

    /** HTK/Slaney-normalized filter bank is exported from the PC reference. */
    public static float[] mel(float[] signal, float[] bank) {
        int frames = 1 + signal.length / 160;
        if (frames != 603 || bank.length != 128*513) throw new IllegalArgumentException("Mel contract");
        float[] out = new float[128*608];
        double[] re=new double[1024], im=new double[1024];
        for (int t=0; t<frames; t++) {
            for (int i=0; i<1024; i++) re[i]=signal[reflect(t*160-512+i, signal.length)]*MEL_WINDOW[i];
            Arrays.fill(im,0); fft(re,im,false);
            for (int f=0; f<=512; f++) re[f]=Math.hypot(re[f],im[f]);
            for (int m=0; m<128; m++) {
                double value=0;
                for (int f=0; f<=512; f++) value+=bank[m*513+f]*re[f];
                out[m*608+t]=(float)Math.log(Math.max(1e-5,value));
            }
        }
        for (int m=0; m<128; m++) for (int t=frames; t<608; t++) out[m*608+t]=out[m*608+reflect(t,frames)];
        return out;
    }

    public static float[] pitch(float[] salience, int semitones) {
        if (salience.length != 608*360 || Math.abs(semitones)>12) throw new IllegalArgumentException("Pitch contract");
        float[] out = new float[600];
        for (int t=0; t<out.length; t++) {
            int center=0; float max=0;
            for (int j=0; j<360; j++) if (salience[t*360+j]>max) { max=salience[t*360+j]; center=j; }
            if (max<=.03f) continue;
            double sum=0, weight=0;
            for (int j=Math.max(0,center-4); j<=Math.min(359,center+4); j++) {
                double w=salience[t*360+j]; sum+=w*(20*j+1997.3794084376191); weight+=w;
            }
            out[t]=(float)(10*Math.pow(2,sum/weight/1200+semitones/12.));
        }
        return out;
    }

    /** Low-latency F0 estimate used only by the optional fastest mode. */
    public static float[] fastPitch(float[] signal,int semitones) {
        if(signal.length!=96320||Math.abs(semitones)>12)throw new IllegalArgumentException("Fast pitch contract");
        float[] sparse=new float[600]; final int window=480,minLag=15,maxLag=320;double[] correlations=new double[maxLag+1];
        for(int t=0;t<sparse.length;t+=2){
            int center=t*160+240,start=center-window/2;double energy=0;
            for(int i=0;i<window;i++){double v=signal[reflect(start+i,signal.length)];energy+=v*v;}
            if(energy/window<1e-7)continue;
            Arrays.fill(correlations,-2);double best=-1;int bestLag=0;
            for(int lag=minLag;lag<=maxLag;lag+=2){
                double sum=0,a=0,b=0;
                for(int i=lag;i<window;i++){
                    double x=signal[reflect(start+i,signal.length)],y=signal[reflect(start+i-lag,signal.length)];
                    sum+=x*y;a+=x*x;b+=y*y;
                }
                double correlation=sum/Math.sqrt(Math.max(1e-18,a*b));
                correlations[lag]=correlation;
                if(correlation>best){best=correlation;bestLag=lag;}
            }
            double threshold=Math.max(.45,best*.88);
            for(int lag=minLag;lag<=maxLag-2;lag+=2){
                if(correlations[lag]>=threshold&&correlations[lag]>=correlations[Math.max(minLag,lag-2)]&&
                        correlations[lag]>=correlations[lag+2]){bestLag=lag;best=correlations[lag];break;}
            }
            int from=Math.max(minLag,bestLag-2),to=Math.min(maxLag,bestLag+2);
            for(int lag=from;lag<=to;lag++){
                double sum=0,a=0,b=0;
                for(int i=lag;i<window;i++){
                    double x=signal[reflect(start+i,signal.length)],y=signal[reflect(start+i-lag,signal.length)];
                    sum+=x*y;a+=x*x;b+=y*y;
                }
                double correlation=sum/Math.sqrt(Math.max(1e-18,a*b));
                if(correlation>best){best=correlation;bestLag=lag;}
            }
            if(best>.32&&bestLag>0)sparse[t]=(float)(16000./bestLag*Math.pow(2,semitones/12.));
        }
        for(int t=1;t<sparse.length;t+=2){float a=sparse[t-1],b=t+1<sparse.length?sparse[t+1]:a;sparse[t]=a>0&&b>0?(a+b)*.5f:Math.max(a,b);}
        float[] out=sparse.clone(),values=new float[5];
        for(int t=2;t<out.length-2;t++){
            for(int i=-2;i<=2;i++)values[i+2]=sparse[t+i];Arrays.sort(values);
            if(values[2]>0)out[t]=values[2];
        }
        return out;
    }

    public static long[] coarse(float[] pitch) {
        long[] out=new long[pitch.length];
        double low=1127*Math.log1p(50/700.), high=1127*Math.log1p(1100/700.);
        for (int i=0; i<out.length; i++) out[i]=(long)Math.rint(Math.max(1,Math.min(255,(1127*Math.log1p(pitch[i]/700.)-low)*254/(high-low)+1)));
        return out;
    }

    public static void checkFinite(float[] values) {
        for (float value : values) if (!Float.isFinite(value)) throw new IllegalArgumentException("Non-finite audio/model output");
    }
}
