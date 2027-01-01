package local.y700.sensevoice;

// Auxiliary KWS only. Delayed linear prediction leaves early speech intact.
// No allocation or file retention. Time constants assume 20 ms blocks.
final class FarField {
    final float[] raw=new float[320], clean=new float[320];
    private final short[][] past=new short[4][320];
    private int cursor,hold;
    private double floor=16,level=1;
    private double memory;
    boolean noisy;
    void clear(){
        for(short[] p:past)java.util.Arrays.fill(p,(short)0);
        java.util.Arrays.fill(raw,0);java.util.Arrays.fill(clean,0);
        hold=cursor=0;memory=0;floor=16;level=1;noisy=false;
    }
    boolean prepare(short[] p,short[] ns,int prob,int snr){
        double xx=1,yy=1,xy=0,zz=1;
        short[] history=past[cursor];
        for(int i=0;i<320;i++){
            double a=p[i],b=history[i],z=ns[i];
            xx+=a*a;yy+=b*b;xy+=a*b;zz+=z*z;
        }
        double rms=Math.sqrt(xx/320);
        if(prob<30)floor+=(Math.min(4*floor,rms)-floor)*(rms<floor?.12:.012);
        floor=Math.max(3,floor);
        noisy=rms<floor*2.3&&snr<55;
        if(rms>Math.max(8,1.45*floor)||prob>=35)hold=48;
        else if(hold>0)hold--;
        double prediction=xx<yy&&xy>0?Math.min(.24,.48*xy/yy):0;
        double target=Math.min(16,Math.max(1,1100/(rms+1)));
        level+=(target-level)*(target<level?.55:.14);
        double scale=Math.min(3,Math.sqrt(xx/zz));
        double share=noisy?.65:.18;
        for(int i=0;i<320;i++){
            double z=p[i]-prediction*history[i];
            history[i]=p[i];
            double high=z-.58*memory;
            memory=z;
            raw[i]=clip(p[i]*level);
            clean[i]=clip(level*((1-share)*high+share*ns[i]*scale));
        }
        cursor=(cursor+1)%4;
        return hold>0;
    }
    private static float clip(double a){return (float)Math.max(-1,Math.min(1,a/32768));}
}