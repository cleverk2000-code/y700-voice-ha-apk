package local.y700.sensevoice;

/** Per-stream secondary delay estimator. Uses a band-limited derivative
 * only for steering. No changes to the samples being mixed. */
final class SpeechDelay {
    private static final int M=7, GUARD=16;
    private final int[] a=new int[960], b=new int[960];
    private final double[] scores=new double[2*GUARD+1];
    private int last, votes;
    int candidate, accepted;
    double peak, improvement;

    void reset(){
        candidate=accepted=last=votes=0;
        peak=improvement=0;
    }

    // Difference of adjacent four-sample means: rejects DC, first null at
    // 12 kHz and useful weight around 3-6 kHz. Scale cancels in NCC.
    private static int band(short[] p,int i){
        return p[i]+p[i-2]+p[i-4]+p[i-6]-p[i-8]-p[i-10]-p[i-12]-p[i-14];
    }
    private double corr(int lag,int start,int stop){
        double ab=0,aa=0,bb=0;
        for(int i=start;i<stop;i+=2){
            double l=a[i],r=b[i+lag];
            aa+=l*l;bb+=r*r;ab+=l*r;
        }
        return Math.min(aa,bb)>=(stop-start)*32?ab/Math.sqrt(aa*bb):0;
    }

    double estimate(short[] pcm){
        try { return measure(pcm); }
        finally { java.util.Arrays.fill(a,0); java.util.Arrays.fill(b,0); }
    }
    private double measure(short[] pcm){
        for(int i=7;i<960;i++){
            a[i]=band(pcm,2*i);
            b[i]=band(pcm,2*i+1);
        }
        accepted=candidate=0;
        peak=0;
        for(int d=-GUARD;d<=GUARD;d++){
            double c=corr(d,24,936);
            scores[d+GUARD]=c;
            if(c>peak){peak=c;candidate=d;}
        }
        improvement=peak-scores[GUARD];
        int shift=Math.abs(candidate);
        if(shift==0||shift>M||peak<.50||improvement<.045)return reject();
        // Reject near-tied distant peaks (e.g. periodic tones).
        for(int d=-GUARD;d<=GUARD;d++)
            if(Math.abs(d-candidate)>2&&scores[d+GUARD]>peak-.065)return reject();
        // Require improvement in both halves, not just around a transient.
        for(int start=24;start<936;start+=456){
            double c=corr(candidate,start,start+456);
            if(c<.37||c-corr(0,start,start+456)<.018)return reject();
        }
        votes=last*candidate>0&&Math.abs(candidate-last)<=1?Math.min(5,votes+1):1;
        last=candidate;
        if(votes<(shift==1?4:3))return 0;
        accepted=candidate;
        // Bound the secondary path to 45% of the mix (20% at one sample).
        return (shift==1?.20:.45)*Math.min(1,(peak-.40)/.38)*Math.min(1,improvement/.18);
    }
    double fraction(){
        int k=GUARD+accepted;
        return SpatialNoise.offset(scores[k-1],scores[k],scores[k+1]);
    }
    private double reject(){last=votes=0;return 0;}
}
