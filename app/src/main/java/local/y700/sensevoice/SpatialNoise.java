package local.y700.sensevoice;

// Real, diagonally loaded two-sensor MVDR after steering. Estimate only
// during non-speech, with separate lagged cross terms for each direction.
final class SpatialNoise {
    private final double[] cross=new double[15];
    private double l,r;
    private int frames;
    void clear(){frames=0;l=r=0;java.util.Arrays.fill(cross,0);}
    void learn(short[] p,double vl,double vr){
        if(Math.min(vl,vr)<16||Math.max(vl,vr)>16*Math.min(vl,vr))return;
        double power=vl+vr;
        if(frames>=10&&power>6*(l+r))return;
        double a=1.0/Math.min(60,++frames);
        l+=a*(vl-l);r+=a*(vr-r);
        for(int d=-7;d<=7;d++){
            double x=0,y=0,xy=0;
            for(int i=8;i<952;i+=4){
                double u=p[2*i],v=p[2*(i+d)+1];
                x+=u;y+=v;xy+=u*v;
            }
            cross[d+7]+=a*((xy-x*y/236)/236-cross[d+7]);
        }
    }
    double left(int d){
        if(frames<20)return .5;
        double c=Math.max(-Math.sqrt(l*r),Math.min(Math.sqrt(l*r),cross[d+7]));
        double load=.12*(l+r);
        return Math.max(.34,Math.min(.66,(r+load-c)/(l+r+2*load-2*c)));
    }
    static double offset(double a,double b,double c){
        if(b<=a||b<=c||2*b-a-c<.012)return 0;
        return Math.max(-.45,Math.min(.45,.5*(c-a)/(2*b-a-c)));
    }
}