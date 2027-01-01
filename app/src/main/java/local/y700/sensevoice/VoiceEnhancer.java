package local.y700.sensevoice;

import java.util.Arrays;

/** One instance per utterance. 20 ms / 16 kHz. Never changes frame length,
 * the endpoint detector, or the idle wake path. No microphone samples retained. */
final class VoiceEnhancer {
    private static final int N=512, K=16;
    private final double[] x=new double[N], y=new double[N], cos=new double[N], sin=new double[N];
    private final double[] floor=new double[K], late=new double[K], prev=new double[K],
        gain=new double[K], power=new double[K];
    private final short[] output=new short[320];
    private int frames;
    private boolean bypass;
    // Three log-power/VAD inputs, eight tanh units, one Wiener amplitude estimate.
    private static final double[] W={0.801324702,-0.161664109,1.078423286,0.291367228,0.527005200,0.225318369,0.145414571,-0.255076360,0.942269527,0.296225087,0.659569832,0.090876590,-0.324350998,0.550165524,0.299860595,0.207728984,0.180944690,0.847336240,-0.312403449,0.642346476,-0.467236884,-0.576643309,-2.132763828,0.850284234,0.488758372,-1.148346326,0.002814654,-1.186046895,-0.168214807,0.489449550,0.077017140,-0.740391982,-1.147951179,0.742757416,-0.250789712,0.075138869,0.196272257,1.473228711,0.156673321,0.397647227};
    private static final double B=-0.41188632259502406;
    VoiceEnhancer(){
        Arrays.fill(gain,1);
        for(int i=0;i<N;i++){cos[i]=Math.cos(2*Math.PI*i/N);sin[i]=Math.sin(2*Math.PI*i/N);}
    }
    static double mask(double a,double b,double p){
        double v=B;
        for(int i=0;i<W.length;i+=5)
            v+=W[i+4]*Math.tanh(W[i]*a+W[i+1]*b+W[i+2]*p+W[i+3]);
        return Math.max(0,Math.min(1,v));
    }
    private void fft(boolean inverse){
        for(int i=1,j=0;i<N;i++){
            int bit=N/2;
            while((j&bit)!=0){j^=bit;bit>>=1;}
            j^=bit;
            if(i<j){double t=x[i];x[i]=x[j];x[j]=t;t=y[i];y[i]=y[j];y[j]=t;}
        }
        for(int h=1;h<N;h*=2)
            for(int k=0;k<N;k+=2*h)
                for(int i=0;i<h;i++){
                    int u=i*N/(2*h),a=k+i,b=a+h;
                    double c=cos[u],s=inverse?sin[u]:-sin[u];
                    double r=c*x[b]-s*y[b],t=s*x[b]+c*y[b];
                    x[b]=x[a]-r;y[b]=y[a]-t;x[a]+=r;y[a]+=t;
                }
    }
    private void spectrum(double[] bands,double pitch){
        Arrays.fill(y,0);fft(false);Arrays.fill(bands,0);
        for(int i=1;i<=256;i++){
            int b=(int)(i*pitch/16);
            if(b<K)bands[b]+=(x[i]*x[i]+y[i]*y[i])/(N*N);
        }
    }
    private static double ratio(double a,double b){
        return Math.max(-3,Math.min(6,Math.log((a+1)/(b+1))));
    }
    short[] apply(short[] pcm,int probability,boolean voiced){
        if(bypass||pcm.length!=320)return pcm;
        try{
            // Reflect frame edges for zero extra buffering.
            for(int i=0;i<N;i++){
                int q=i-96;x[i]=pcm[q<0?-1-q:q<320?q:639-q];
            }
            spectrum(power,1);
            double p=Math.min(1,Math.max(0,probability/100.0));
            double[] echo=reference==null?null:match();
            for(int i=0;i<K;i++){
                double v=power[i];
                if(frames==0)floor[i]=voiced?v*.01:v;
                if(!voiced&&p<.35)floor[i]+=(v-floor[i])*(v<floor[i]?.2:.035);
                // Estimate late reverberant energy with a delayed decaying envelope.
                late[i]=late[i]*.73+prev[i]*.035;
                boolean onset=v>prev[i]*2.5;
                prev[i]=v;
                double target=1;
                if(reference==null&&frames>=5&&!onset&&!voiced&&p<.42){
                    double w=mask(ratio(v,floor[i]),ratio(v,late[i]),p);
                    double tail=Math.min(1,late[i]/(v+1));
                    target=Math.max(.70,1-.23*(1-w)-.10*tail);
                }
                if(echo!=null){
                    double share=Math.min(1,echoScale*echo[i]/(v+1));
                    target=1-.50*share;
                }
                gain[i]+=(target-gain[i])*(target>gain[i]?1:.48);
            }
            frames++;
            if(frames<6||reference!=null&&echo==null||reference==null&&(voiced||p>=.42))return pcm;
            for(int i=0;i<N;i++){
                double pos=Math.max(0,Math.min(K-1,Math.min(i,N-i)/16.0-.5));
                int a=(int)pos;
                double g=gain[a]+(pos-a)*(gain[Math.min(K-1,a+1)]-gain[a]);
                x[i]*=g;y[i]*=g;
            }
            fft(true);
            // If waveform coherence survives the output pitch engine, subtract
            // only the projection shared with the reference. Otherwise keep
            // the conservative spectral estimate above.
            if(echo!=null)project(pcm);

            for(int i=0;i<320;i++){
                double v=x[i+96]/N;
                if(!Double.isFinite(v)||Math.abs(v)>31000)return pcm;
                double mix=Math.min(1,Math.min(i,319-i)/24.0);
                output[i]=(short)Math.round(pcm[i]+mix*(v-pcm[i]));
            }
            return output;
        }catch(RuntimeException ex){bypass=true;return pcm;}
    }

    // TTS-only spectral echo suppression. Android changes pitch at constant
    // duration. Align short histories, not absolute wall-clock timestamps.
    private byte[] reference;
    private int hz,channels,delay=-99,stable;
    private double pitch,echoScale;
    private final double[][] ref=new double[64][K], mic=new double[8][K];
    VoiceEnhancer(byte[] data,int rate,int ch,int bits,int percent){
        this();
        if(bits==16&&ch>=1&&ch<=2&&rate>=8000&&rate<=96000&&percent>=80&&percent<=130){
            reference=data;hz=rate;channels=ch;pitch=percent*.01;
        }
    }
    private double[] match(){
        System.arraycopy(power,0,mic[frames%8],0,K);
        // Save this frame's frequency bins while computing the next reference.
        System.arraycopy(x,0,sx,0,N);System.arraycopy(y,0,sy,0,N);
        for(int i=0;i<N;i++){
            int q=i-96;
            int t=q<0?-q-1:q<320?q:639-q;
            x[i]=sample(frames*320+t);
        }
        spectrum(ref[frames%64],pitch);
        System.arraycopy(sx,0,x,0,N);System.arraycopy(sy,0,y,0,N);
        if(frames<7)return null;
        double best=.90; int at=-1;
        for(int d=0;d<=Math.min(50,frames-7);d++){
            double cross=0,left=0,right=0;
            for(int k=0;k<8;k++)for(int b=0;b<K;b++){
                double u=mic[(frames-k)%8][b],v=ref[(frames-d-k)%64][b];
                cross+=Math.sqrt(u*v);left+=u;right+=v;
            }
            double c=cross/Math.sqrt(left*right+1);
            if(left>400&&right>400&&c>best){best=c;at=d;}
        }
        if(at<0){stable=0;return null;}
        stable=Math.abs(at-delay)<=1?stable+1:1;delay=at;
        if(stable<3)return null;
        double[] r=ref[(frames-at)%64];
        double a=0,b=0,c=0;
        for(int i=0;i<K;i++){a+=power[i];b+=r[i];c+=Math.sqrt(power[i]*r[i]);}
        if(a<50||b<50||c<.93*Math.sqrt(a*b))return null;
        echoScale=a/b;
        return r;
    }
    private final double[] taps=new double[12], referenceBlock=new double[331], residual=new double[320];
    private int priorOffset=Integer.MIN_VALUE;
    private void project(short[] pcm){
        int base=(frames-1-delay)*320;
        double best=.64,coefficient=0;
        int shift=0;
        for(int lag=-160;lag<=160;lag++){
            double xy=0,xx=1,yy=1;
            for(int j=0;j<320;j+=4){
                double a=pcm[j],b=sample(base+lag+j);
                xx+=a*a;yy+=b*b;xy+=a*b;
            }
            double score=xy*xy/(xx*yy);
            if(score>best){best=score;shift=lag;}
        }
        if(best<=.64)return;
        double ab=0,aa=1,bb=1;
        for(int j=0;j<320;j++){
            double a=pcm[j],b=sample(base+shift+j);
            aa+=a*a;bb+=b*b;ab+=a*b;
        }
        if(ab*ab<.64*aa*bb)return;
        coefficient=ab/bb;
        // NLMS adapts only after the spectral and waveform coherence checks.
        int offset=shift-delay*320;
        if(offset!=priorOffset){
            java.util.Arrays.fill(taps,0);taps[0]=coefficient;priorOffset=offset;
        }
        for(int i=0;i<331;i++)referenceBlock[i]=sample(base+shift+i-11);
        double total=0;
        for(int j=0;j<320;j++){
            double pred=0,norm=10000;
            for(int k=0;k<taps.length;k++){
                double u=referenceBlock[j+11-k];pred+=taps[k]*u;norm+=u*u;
            }
            double err=pcm[j]-pred;
            residual[j]=err;total+=err*err;
            for(int k=0;k<taps.length;k++)taps[k]+=.14*err*referenceBlock[j+11-k]/norm;
        }
        boolean better=total<aa-ab*ab/bb;
        if(!better)priorOffset=Integer.MIN_VALUE;
        for(int j=0;j<320;j++){
            double e=better?residual[j]:pcm[j]-coefficient*referenceBlock[j+11];
            x[j+96]=N*(.35*pcm[j]+.65*e);
        }
        java.util.Arrays.fill(referenceBlock,0);java.util.Arrays.fill(residual,0);
    }
    private double sample(int index){
        if(index<0)return 0;
        long off=(index*(long)hz/16000)*2*channels;
        if(off+2*channels>reference.length)return 0;
        int j=(int)off;
        double a=(short)((reference[j]&255)|(reference[j+1]<<8));
        return channels==1?a:(a+(short)((reference[j+2]&255)|(reference[j+3]<<8)))*.5;
    }
    private final double[] sx=new double[N],sy=new double[N];
}
