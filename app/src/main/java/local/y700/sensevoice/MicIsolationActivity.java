package local.y700.sensevoice;

import android.app.Activity;
import android.os.*;
import android.media.*;
import android.util.Log;
import android.widget.TextView;
import java.util.*;

/**
 * Reference Check.java capture entry point (previous 48kHz diagnostic).
 * Same apk/UID/SDK/role as Y700 Voice; no other recorders may start.
 * The only experiment controls are the diagnostic lease and stage.
 * No AudioTrack, no playback, no network, no PCM logs/files.
 */
public final class MicIsolationActivity extends Activity {
    private static final String TAG="Y700ColdMic";
    volatile boolean active=true;
    private AudioManager am;
    private int stage;
    private int variant;
    private boolean aaudio;
    private static void log(String message){Log.i(TAG,message);}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        String op=getIntent().getStringExtra("op");
        if("prepare".equals(op)){
            log("PREPARED "+MicIsolationGate.arm(this));finish();return;
        }
        if("restore".equals(op)){
            MicIsolationGate.clear(this);
            // Remain a visible activity while Android starts opted-in FGS.
            new Handler(Looper.getMainLooper()).postDelayed(this::finish,1800);return;
        }
        if(!"run".equals(op)||!MicIsolationGate.active(this)){log("NOT_ARMED");finish();return;}
        getWindow().addFlags(128);
        TextView v=new TextView(this);v.setText("Y700 마이크 경로 진단 중 · 소리 재생 없음");setContentView(v);
        stage=getIntent().getIntExtra("stage",0);
        variant=getIntent().getIntExtra("variant",0);
        aaudio=getIntent().getBooleanExtra("aaudio",false);
        am=getSystemService(AudioManager.class);
        new Thread(this::test,"exact-y700-cold-microphone-probe").start();
    }
    @Override public void onPause(){active=false;super.onPause();}
    private boolean current(){return active&&MicIsolationGate.active(this);}
    private boolean zeroClients(){
        long until=SystemClock.elapsedRealtime()+7000L;
        int zero=0;
        while(current()&&SystemClock.elapsedRealtime()<until){
            int count=am.getActiveRecordingConfigurations().size();
            if(count==0){if(++zero>=5)return true;}
            else zero=0;
            SystemClock.sleep(120);
        }
        return false;
    }
    void test(){
        AutoCloseable modules=null;
        try{
            if(!current()||stage<0||stage>4){log("COLD_DONE stage="+stage+" pass=false reason=invalid");return;}
            SystemClock.sleep(900);
            if(!zeroClients()){log("COLD_DONE stage="+stage+" pass=false reason=other_capture");return;}
            modules=MicIsolationGate.stage(this,stage);
            if(!zeroClients()){log("COLD_DONE stage="+stage+" pass=false reason=other_capture_after_stage");return;}
            log("COLD_READY stage="+stage+" active_recordings=0 sdk="+Build.VERSION.SDK_INT+
                " target="+getApplicationInfo().targetSdkVersion+" audio_mode="+am.getMode()+
                " raw="+am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED));
            if(aaudio){
                boolean available=AAudioMicProbe.supported();
                if(!available){log("AAUDIO_DONE pass=false reason=api_lt34");return;}
                AAudioMicProbe.load();
                boolean normal=aaudioProbe(0);
                if(!zeroClients())throw new IllegalStateException("native_active");
                boolean fast=aaudioProbe(1);
                log("AAUDIO_DONE pass="+(normal||fast)+" normal="+normal+" low="+fast);
                return;
            }
            ArrayList<AudioDeviceInfo> devices=new ArrayList<>();
            for(AudioDeviceInfo d:am.getDevices(AudioManager.GET_DEVICES_INPUTS))if(d.getType()==15)devices.add(d);
            AudioDeviceInfo mic=devices.stream().filter(d->d.getId()==17).findFirst().orElse(null);
            boolean pass=stage==0||variant==0?probe(9,48000,0,null):mic!=null&&probe(variant==2?6:9,48000,2,mic);
            if(stage==0){
                if(mic!=null){
                    if(!zeroClients())throw new IllegalStateException("active");
                    boolean r1=probe(9,48000,2,mic);
                    if(!zeroClients())throw new IllegalStateException("active");
                    boolean r2=probe(6,48000,2,mic);
                    pass=pass||r1||r2;
                }
            }
            log("COLD_DONE stage="+stage+" pass="+pass+" reason=complete");
        }catch(Throwable t){log("COLD_DONE stage="+stage+" pass=false reason="+t.getClass().getSimpleName());}
        finally{if(modules!=null)try{modules.close();}catch(Exception ignored){}
            runOnUiThread(this::finish);}
    }
    /** Native callback captures exactly 160ms warmup + 14.4s of 48k stereo
     * client frames. Hardware query APIs are distinct from the client format.
     * The callback consumes PCM immediately; Java sees scalar values only. */
    private boolean aaudioProbe(int low){
        String tag="low="+low;
        long handle=AAudioMicProbe.open(low,17,9);
        if(handle<=0){log("AAUDIO_RESULT "+tag+" pass=false open_error="+handle);return false;}
        long begun=SystemClock.elapsedRealtime();
        long[] m=null;
        int min=999,max=0,invalid=0,maxClients=0;
        boolean routed=false;
        long reportAt=240000;
        try{
            while(current()&&SystemClock.elapsedRealtime()-begun<23000){
                m=AAudioMicProbe.stats(handle);
                if(m==null||m.length!=22)throw new IllegalStateException("native_stats");
                if(m[17]!=0){log("AAUDIO_ERROR "+tag+" code="+m[17]);break;}
                int clients=am.getActiveRecordingConfigurations().size();
                maxClients=Math.max(maxClients,clients);
                if(m[0]>0){
                    min=Math.min(min,(int)m[5]);max=Math.max(max,(int)m[5]);
                    if(m[5]!=2||m[6]!=48000||m[7]<=0||
                       m[8]!=2||m[9]!=48000||m[10]!=1||m[12]!=1||m[13]!=17||m[14]!=9||clients>1)invalid++;
                    if(!routed){
                        log("AAUDIO_ROUTE "+tag+" app="+m[8]+" rate="+m[9]+" format="+m[10]+
                            " hal="+m[5]+" hw_rate="+m[6]+" hw_format="+m[7]+
                            " performance="+m[11]+" shared="+m[12]+" device="+m[13]+" preset="+m[14]+
                            " session="+m[21]+" burst="+m[19]+" buffer="+m[20]+" configs="+clients);
                        routed=true;
                    }
                    if(m[0]>=reportAt){log("AAUDIO_PROGRESS "+tag+" frames="+m[0]+" min_hal="+min+" max_hal="+max+" configs="+clients);reportAt+=240000;}
                }
                if(m[0]>=691200)break;
                SystemClock.sleep(150);
            }
            if(m==null){log("AAUDIO_RESULT "+tag+" pass=false reason=empty");return false;}
            // Wait-free aggregate counters have settled because count is updated
            // last per callback and no samples enter after 691,200.
            long n=m[0],diff=m[1],l=m[2],r=m[3],cross=m[4];
            double corr=cross/Math.sqrt(Math.max(1.0,(double)l*r));
            long elapsed=SystemClock.elapsedRealtime()-begun;
            boolean modeMatched=(low==0?m[11]==10:m[11]==12);
            boolean ok=current()&&n==691200&&min==2&&max==2&&invalid==0&&m[17]==0&&
                maxClients<=1&&modeMatched&&diff>0&&l>0&&r>0&&Math.abs(corr)<0.9995&&elapsed>=14000;
            log("AAUDIO_RESULT "+tag+" pass="+ok+" frames="+n+" min_hal="+min+" max_hal="+max+
                " hw_rate="+m[6]+" hw_format="+m[7]+" performance="+m[11]+" shared="+m[12]+
                " device="+m[13]+" preset="+m[14]+" invalid="+invalid+" configs="+maxClients+
                " callbacks="+m[18]+" xrun="+m[15]+" error="+m[17]+" elapsed_ms="+elapsed+
                " corr1k="+Math.round(1000*corr)+" diff="+diff+
                " rms_l="+(long)Math.sqrt(l/Math.max(1L,n))+" rms_r="+(long)Math.sqrt(r/Math.max(1L,n)));
            return ok;
        }catch(Throwable t){log("AAUDIO_RESULT "+tag+" pass=false reason="+t.getClass().getSimpleName());return false;}
        finally{AAudioMicProbe.close(handle);}
    }
    boolean probe(int src,int rate,int mode,AudioDeviceInfo device){
        if(!current())return false;
        String tag="stage="+stage+" src="+src+" mode="+mode+" pref="+(device==null?0:device.getId());
        AudioRecord r=null;
        short[] buf=new short[rate/25];
        short[] mono=new short[320];
        WakeBeamformer beamformer=null;
        try{
            // Exact successful diagnostic builder, no min-buffer query or other flags.
            AudioFormat.Builder f=new AudioFormat.Builder().setSampleRate(rate).setEncoding(2);
            if(mode==1)f.setChannelIndexMask(3);else f.setChannelMask(mode==3?16:12);
            r=new AudioRecord.Builder().setAudioSource(src).setAudioFormat(f.build()).setBufferSizeInBytes(rate).build();
            if(device!=null&&!r.setPreferredDevice(device)){log("COLD_ROUTE "+tag+" rejected=true");return false;}
            r.startRecording();
            for(int i=0;i<8;i++)if(!current()||r.read(buf,0,buf.length)<=0)throw new IllegalStateException("warmup");
            AudioRecordingConfiguration config=r.getActiveRecordingConfiguration();
            AudioDeviceInfo routed=r.getRoutedDevice();
            if(config==null){log("COLD_ROUTE "+tag+" missing_config=true");return false;}
            int ch=config.getFormat().getChannelCount(), min=ch,max=ch,mask=config.getFormat().getChannelMask();
            int routeId=routed==null?0:routed.getId();
            int visible=am.getActiveRecordingConfigurations().size();
            int frames=0, beamFrames=0, invalid=0, bad=0;
            boolean pair=false;
            long left=0,right=0,cross=0,neq=0,n=0;
            int session=r.getAudioSessionId();
            log("COLD_ROUTE "+tag+" session="+session+" device="+routeId+" app="+r.getChannelCount()+
                " hal="+ch+" rate="+config.getFormat().getSampleRate()+" mask="+Integer.toHexString(mask)+
                " mute="+config.isClientSilenced()+" actual_src="+config.getAudioSource()+" visible="+visible);
            beamformer=new WakeBeamformer();
            for(int i=0;i<720&&current();i++){
                int size=r.read(buf,0,buf.length);
                if(size<=0)break;
                if(size==1920)frames++;
                if(i%25==0||i==719){
                    config=r.getActiveRecordingConfiguration();
                    routed=r.getRoutedDevice();
                    int count=config==null?0:config.getFormat().getChannelCount();
                    min=Math.min(min,count);max=Math.max(max,count);
                    visible=Math.max(visible,am.getActiveRecordingConfigurations().size());
                    if(config==null||config.getClientAudioSessionId()!=session||config.isClientSilenced()||
                        config.getClientAudioSource()!=src||config.getAudioSource()!=src||
                        config.getClientFormat().getChannelCount()!=2||config.getClientFormat().getSampleRate()!=48000||
                        config.getFormat().getEncoding()!=2||config.getFormat().getSampleRate()!=48000||
                        config.getFormat().getChannelCount()!=2||config.getFormat().getChannelMask()!=12||
                        routed==null||routed.getType()!=15||routed.getId()!=routeId)invalid++;
                }
                if(size==1920&&invalid==0){
                    beamformer.process(buf,mono);beamFrames++;
                    if(beamformer.getDegraded())bad++;
                    pair|=beamformer.getPairEvidence();
                }
                for(int j=16;j+17<size;j+=2){
                    int a=buf[j],b=buf[j+1];if(a!=b)neq++;
                    left+=(long)a*a;right+=(long)b*b;cross+=(long)a*b;n++;
                }
                if(i==249||i==499)log("COLD_PROGRESS "+tag+" session="+session+" frames="+frames+
                    " min_hal="+min+" max_hal="+max+" visible="+visible);
            }
            boolean ok=current()&&frames==720&&beamFrames==720&&min==2&&max==2&&invalid==0&&visible==1&&bad==0&&r.getChannelCount()==2;
            long corr=Math.round(1000*cross/Math.sqrt(Math.max(1.0,(double)left*right)));
            log("COLD_RESULT "+tag+" session="+session+" pass="+ok+" frames="+frames+
                " beam="+beamFrames+" min_hal="+min+" max_hal="+max+" invalid="+invalid+" visible="+visible+
                " pair="+pair+" bad="+bad+" corr1k="+corr+" diff="+neq+" rms_l="+(long)Math.sqrt(left/Math.max(1L,n))+
                " rms_r="+(long)Math.sqrt(right/Math.max(1L,n)));
            return ok;
        }catch(Throwable t){log("COLD_RESULT "+tag+" error="+t.getClass().getSimpleName());return false;}
        finally{
            if(r!=null)try{r.release();}catch(Exception ignored){}
            if(beamformer!=null)beamformer.close();
            Arrays.fill(buf,(short)0);Arrays.fill(mono,(short)0);
        }
    }
}
