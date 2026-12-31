package org.robbiemed.kotts;

import android.app.Activity;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.*;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.view.*;
import android.widget.*;
import org.robbiemed.kotts.engine.KoreanNormalizer;
import org.robbiemed.kotts.provider.Provider;
import org.robbiemed.kotts.provider.Providers;
import local.y700.sensevoice.SpeechParts;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private static final String[] VOICES={"F1","F2","F3","F4","F5","M1","M2","M3","M4","M5"};
    private static final String[] MODES={"Y700 동일 · Supertonic + 영어 Google","Y700 Google TTS 모드","Supertonic 단독 음색 비교"};
    private static final String KO="안녕하세요. 오늘도 즐거운 하루 보내세요. 궁금한 점이 있으면 언제든 말해 주세요.";
    private static final String EN="Glimmer. A soft and faint light. The stars glimmer in the night sky.";
    private static final String MIX="Glimmer. 희미하게 반짝이는 빛이라는 뜻이에요. The stars glimmer in the night sky.";
    private static final int BG=0xff111820,CARD=0xff1d2935,FG=0xfff1f6fb,MUTED=0xffaab9c7,ACCENT=0xff58c7f6;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private LinearLayout body, section;
    private TextView modelInfo,status,rateLabel,pitchLabel,settingsLabel;
    private Button download,play,stop;
    private EditText input;
    private int mode=0,voiceIndex=0,rate=96,pitch=100;
    private volatile int generation=0;
    private volatile boolean destroyed=false;
    private boolean busy=false,verifying=false;
    private MediaPlayer player;
    private File playbackFile;
    private TextToSpeech google;
    private volatile boolean googleReady=false;
    private final CountDownLatch googleInit=new CountDownLatch(1);
    private volatile CountDownLatch googleDone;
    private volatile String googleId;
    private volatile boolean googleOk;
    private final Runnable poll=new Runnable(){public void run(){if(!destroyed){refreshModel();ui.postDelayed(this,1200);}}};
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        prefs=getSharedPreferences("preview",MODE_PRIVATE);
        mode=Math.max(0,Math.min(2,prefs.getInt("mode",0)));
        voiceIndex=Math.max(0,Math.min(9,prefs.getInt("voice",0)));
        rate=Math.max(75,Math.min(125,prefs.getInt("rate",96)));
        pitch=Math.max(85,Math.min(125,prefs.getInt("pitch",100)));
        ScrollView sc=new ScrollView(this);sc.setFillViewport(true);sc.setBackgroundColor(BG);setContentView(sc);
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(dp(18),dp(18),dp(18),dp(28));sc.addView(body);
        title(body,"Y700 목소리 테스트",26);
        text(body,"Y700 2.7.62 기준 · 현재 F1 / 96%\n휴대폰에서 원하는 톤을 듣고 선택하세요.",14,MUTED);
        group("1  음성 모델");
        modelInfo=text(section,"모델 확인 중…",14,MUTED);
        download=button(section,"Supertonic Compact 다운로드 · 약 190 MB",()->{
            if(ModelManager.installed(this)==null&&ModelManager.progress(this)==null){ModelManager.start(this,ModelManager.COMPACT);refreshModel();}
        },true);
        text(section,"최초 한 번만 Wi-Fi로 다운로드합니다. 설치 후 한국어 합성은 완전히 오프라인입니다.",12,MUTED);
        group("2  목소리와 속도");
        text(section,"엔진",14,MUTED);
        spinner(section,MODES,mode,x->{mode=x;save();});
        text(section,"Supertonic 음색",14,MUTED);
        String[] labels=new String[10];for(int i=0;i<10;i++)labels[i]=(i<5?"여성 ":"남성 ")+VOICES[i];
        spinner(section,labels,voiceIndex,x->{voiceIndex=x;save();});
        rateLabel=text(section,"읽기 속도 · "+rate+"%",16,FG);
        SeekBar sb=new SeekBar(this);sb.setMax(50);sb.setProgress(rate-75);sb.setProgressTintList(ColorStateList.valueOf(ACCENT));section.addView(sb);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar v,int p,boolean fromUser){rate=p+75;rateLabel.setText("읽기 속도 · "+rate+"%");save();}
            public void onStartTrackingTouch(SeekBar v){}public void onStopTrackingTouch(SeekBar v){}
        });
        pitchLabel=text(section,"음높이(피치) · "+pitch+"%",16,FG);
        SeekBar pb=new SeekBar(this);pb.setMax(40);pb.setProgress(pitch-85);pb.setProgressTintList(ColorStateList.valueOf(ACCENT));section.addView(pb);
        pb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar v,int p,boolean fromUser){
                pitch=p+85;pitchLabel.setText("음높이(피치) · "+pitch+"%");save();
                if(fromUser&&player!=null)try{if(player.isPlaying())applyPitch(player,pitch);}catch(Exception e){status.setText("피치 변경을 지원하지 않는 출력 장치입니다.");}
            }
            public void onStartTrackingTouch(SeekBar v){} public void onStopTrackingTouch(SeekBar v){}
        });
        text(section,"피치는 발화 속도를 바꾸지 않고 음높이만 조절합니다. 100%가 원래 음색입니다.",12,MUTED);
        button(section,"추천 · F1 자연스러운 밝은 톤 (100 / 110%)",()->{prefs.edit().putInt("mode",0).putInt("voice",0).putInt("rate",100).putInt("pitch",110).apply();recreate();},false);
        button(section,"비교 · F4 더 밝은 톤 (100 / 105%)",()->{prefs.edit().putInt("mode",0).putInt("voice",3).putInt("rate",100).putInt("pitch",105).apply();recreate();},false);
        button(section,"현재 Y700 값(F1 / 96% / 100%)으로 초기화",()->{prefs.edit().putInt("mode",0).putInt("voice",0).putInt("rate",96).putInt("pitch",100).apply();recreate();},false);
        settingsLabel=text(section,"",15,ACCENT);save();
        button(section,"선택한 설정값 복사",()->{
            String engine=mode==1?"google":"supertonic";
            String v="Y700 TTS: "+engine+" / "+VOICES[voiceIndex]+" / 속도 "+rate+"% / 피치 "+pitch+"%"+(mode==2?" (Supertonic 영어는 비교용)":"");
            ((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Y700 TTS",v));
            Toast.makeText(this,"설정값을 복사했습니다.",Toast.LENGTH_SHORT).show();
        },false);
        group("3  예문 듣기");
        LinearLayout examples=new LinearLayout(this);examples.setOrientation(LinearLayout.HORIZONTAL);section.addView(examples);
        chip(examples,"한국어",()->{input.setText(KO);});
        chip(examples,"영어",()->{input.setText(EN);});
        chip(examples,"한영 혼합",()->{input.setText(MIX);});
        input=new EditText(this);input.setTextColor(FG);input.setHintTextColor(MUTED);
        input.setText(prefs.getString("sample",MIX));input.setTextSize(16);
        input.setGravity(Gravity.TOP);input.setMinLines(4);input.setMaxLines(7);input.setBackground(round(0xff14202c,10));
        input.setPadding(dp(12),dp(10),dp(12),dp(10));section.addView(input,new LinearLayout.LayoutParams(-1,-2));
        play=button(section,"▶  선택한 목소리 듣기",this::speak,true);
        stop=button(section,"■  중지",this::cancel,false);
        status=text(section,"합성 대기",14,MUTED);
        text(section,"Y700 동일 모드는 한국어에 선택한 Supertonic 목소리, 영어에는 오프라인 Google 원어민 음성을 우선 사용합니다. Supertonic 단독 모드는 음색 비교 전용입니다.",12,MUTED);
        initGoogle();ui.post(poll);
    }
    private int dp(float x){return Math.round(x*getResources().getDisplayMetrics().density);}
    private GradientDrawable round(int c,int r){GradientDrawable d=new GradientDrawable();d.setColor(c);d.setCornerRadius(dp(r));return d;}
    private TextView text(LinearLayout parent,String v,int size,int color){
        TextView t=new TextView(this);t.setText(v);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(5),0,dp(5));parent.addView(t);return t;
    }
    private void title(LinearLayout p,String s,int size){TextView t=text(p,s,size,FG);t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);}
    private void group(String s){section=new LinearLayout(this);section.setOrientation(LinearLayout.VERTICAL);section.setPadding(dp(16),dp(12),dp(16),dp(12));section.setBackground(round(CARD,18));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(14);body.addView(section,p);title(section,s,18);}
    private Button button(LinearLayout p,String s,Runnable action,boolean main){
        Button b=new Button(this);b.setAllCaps(false);b.setText(s);b.setTextSize(main?16:14);b.setTextColor(main?BG:FG);b.setMinHeight(dp(46));b.setBackground(round(main?ACCENT:0xff304354,12));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(9);p.addView(b,lp);b.setOnClickListener(v->action.run());return b;
    }
    private void chip(LinearLayout p,String s,Runnable a){
        Button b=new Button(this);b.setAllCaps(false);b.setText(s);b.setTextColor(FG);b.setTextSize(12);b.setBackground(round(0xff304354,10));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(42),1);lp.setMargins(dp(2),dp(4),dp(2),dp(8));p.addView(b,lp);b.setOnClickListener(v->a.run());
    }
    interface Pick{void set(int i);}
    private void spinner(LinearLayout p,String[] arr,int value,Pick pick){
        Spinner s=new Spinner(this);ArrayAdapter<String> aa=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,arr);
        s.setAdapter(aa);s.setSelection(value);p.addView(s,new LinearLayout.LayoutParams(-1,dp(46)));
        s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> a,View v,int i,long id){if(v instanceof TextView)((TextView)v).setTextColor(FG);pick.set(i);}
            public void onNothingSelected(AdapterView<?> a){}
        });
    }
    private void save(){if(prefs==null)return;prefs.edit().putInt("mode",mode).putInt("voice",voiceIndex).putInt("rate",rate).putInt("pitch",pitch).apply();if(settingsLabel!=null)settingsLabel.setText((mode==1?"Google TTS":"Supertonic 3")+" · "+VOICES[voiceIndex]+" · 속도 "+rate+"% · 피치 "+pitch+"%");}
    private void refreshModel(){
        try {
            String installed=ModelManager.installed(this);ModelManager.Progress p=ModelManager.progress(this);
            if(installed!=null){modelInfo.setText("Compact 모델 준비 완료");download.setEnabled(false);return;}
            if(p!=null){
                if(p.failed){modelInfo.setText("다운로드 실패 · 앱을 다시 열거나 버튼을 눌러 재시도");download.setText("모델 다운로드 재시도");download.setEnabled(true);download.setOnClickListener(v->{ModelManager.cancel(this);ModelManager.start(this,ModelManager.COMPACT);refreshModel();});return;}
                modelInfo.setText(p.total>0?"다운로드 중 · "+(p.done*100/p.total)+"%":"다운로드 준비 중");download.setEnabled(false);
                if(!p.running&&!verifying){verifying=true;new Thread(()->{ModelManager.finish(getApplicationContext());ui.post(()->{verifying=false;refreshModel();});}).start();}
            }else{modelInfo.setText("모델 미설치");download.setEnabled(true);}
        }catch(Exception e){modelInfo.setText("모델 상태 확인 실패");}
    }
    private void initGoogle(){
        try{
            if(getPackageManager().queryIntentServices(new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage("com.google.android.tts"),0).isEmpty()){googleInit.countDown();return;}
            google=new TextToSpeech(this,code->ui.post(()->{
                googleReady=code==TextToSpeech.SUCCESS&&google!=null;
                if(googleReady)google.setOnUtteranceProgressListener(new UtteranceProgressListener(){
                    public void onStart(String id){}
                    public void onDone(String id){if(id.equals(googleId)){googleOk=true;CountDownLatch l=googleDone;if(l!=null)l.countDown();}}
                    public void onError(String id){if(id.equals(googleId)){CountDownLatch l=googleDone;if(l!=null)l.countDown();}}
                });
                googleInit.countDown();
            }),"com.google.android.tts");
        }catch(Exception e){googleInit.countDown();}
    }
    private static final class Pcm{
        final byte[] bytes;final int rate,channels;final String label;
        Pcm(byte[] b,int r,int c,String l){bytes=b;rate=r;channels=c;label=l;}
    }
    private Pcm local(String text,String lang,String voice,int speed,int gen)throws Exception{
        if(!ModelManager.COMPACT.equals(ModelManager.installed(this)))throw new IOException("Supertonic Compact 모델을 먼저 다운로드하세요.");
        ByteArrayOutputStream audio=new ByteArrayOutputStream();
        final int[] sr={0};
        String normalized=lang.equals("ko")?KoreanNormalizer.normalize(text):text;
        if(normalized.trim().isEmpty())throw new IOException("읽을 문장이 없습니다.");
        Providers.SUPERTONIC.synth(getApplicationContext(),normalized,lang,voice,speed/100f,new Provider.Sink(){
            public boolean start(int r){sr[0]=r;return gen==generation&&!destroyed;}
            public boolean pcm16(byte[] b,int o,int n){if(gen!=generation||destroyed||audio.size()+n>16000000)return false;audio.write(b,o,n);return true;}
        });
        if(sr[0]==0||audio.size()==0||gen!=generation)throw new IOException("음성 합성이 취소되었거나 실패했습니다.");
        return new Pcm(audio.toByteArray(),sr[0],1,"Supertonic 3 · "+lang+"-"+voice);
    }
    private Pcm googleRun(String text,String lang,int speed,int gen)throws Exception{
        if(!googleReady){googleInit.await(5,TimeUnit.SECONDS);}
        if(!googleReady||google==null)throw new IOException("Google 오프라인 TTS가 준비되지 않았습니다.");
        Voice v=google.getVoices().stream().filter(x->x.getLocale().getLanguage().equals(lang)&&!x.isNetworkConnectionRequired()&&!(x.getFeatures()!=null&&x.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))).max(Comparator.comparingInt((Voice x)->lang.equals("en")&&x.getLocale().getCountry().equals("US")?1:0).thenComparingInt(Voice::getQuality)).orElseThrow(()->new IOException("Google 오프라인 "+lang+" 음성이 없습니다."));
        if(google.setVoice(v)!=TextToSpeech.SUCCESS)throw new IOException("Google 음성 선택 실패");
        google.setSpeechRate(speed/100f);
        File f=File.createTempFile("google-preview-",".wav",getCacheDir());String id=UUID.randomUUID().toString();
        CountDownLatch done=new CountDownLatch(1);googleDone=done;googleId=id;googleOk=false;
        try{
            if(google.synthesizeToFile(text,new Bundle(),f,id)!=TextToSpeech.SUCCESS||!done.await(12,TimeUnit.SECONDS)||!googleOk||gen!=generation)throw new IOException("Google 합성 실패 또는 취소");
            return parseWave(java.nio.file.Files.readAllBytes(f.toPath()),"Google TTS · "+v.getName());
        }finally{googleDone=null;googleId=null;f.delete();}
    }
    private static Pcm parseWave(byte[] data,String label)throws IOException{
        ByteBuffer b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if(data.length<44||b.getInt(0)!=0x46464952||b.getInt(8)!=0x45564157)throw new IOException("PCM WAV 형식 오류");
        int rate=0,ch=0,bits=0,format=0;byte[] pcm=null;
        for(int n=12;n+8<=data.length;){
            int id=b.getInt(n),len=b.getInt(n+4),p=n+8;if(len<0||len>data.length-p)throw new IOException("PCM WAV 길이 오류");
            if(id==0x20746d66&&len>=16){format=b.getShort(p);ch=b.getShort(p+2);rate=b.getInt(p+4);bits=b.getShort(p+14);}
            if(id==0x61746164)pcm=Arrays.copyOfRange(data,p,p+len);
            n=p+len+(len&1);
        }
        if(format!=1||bits!=16||pcm==null||pcm.length==0||ch<1||ch>2||rate<8000||rate>96000)throw new IOException("지원하지 않는 PCM WAV");
        return new Pcm(pcm,rate,ch,label);
    }
    private static byte[] wave(Pcm pcm){
        byte[] x=pcm.bytes;ByteBuffer out=ByteBuffer.allocate(x.length+44).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x46464952).putInt(x.length+36).putInt(0x45564157).putInt(0x20746d66).putInt(16);
        out.putShort((short)1).putShort((short)pcm.channels).putInt(pcm.rate).putInt(pcm.rate*pcm.channels*2).putShort((short)(pcm.channels*2)).putShort((short)16).putInt(0x61746164).putInt(x.length).put(x);return out.array();
    }
    private void speak(){
        if(busy){Toast.makeText(this,"합성 중입니다. 중지를 누른 뒤 다시 시도하세요.",Toast.LENGTH_SHORT).show();return;}
        String text=input.getText().toString().trim();if(text.isEmpty()||text.length()>500){status.setText("1~500자 문장을 입력하세요.");return;}
        prefs.edit().putString("sample",text).apply();cancelPlayback();int gen=++generation,md=mode,sp=rate,pch=pitch;String vc=VOICES[voiceIndex];
        busy=true;play.setEnabled(false);status.setText("음성 합성 중…");
        worker.execute(()->{
            File out=null;
            try{
                List<SpeechParts> parts=SpeechParts.split(text);if(parts.isEmpty())throw new IOException("읽을 문장이 없습니다.");
                LinkedHashSet<String> labels=new LinkedHashSet<>();SpeechParts.Wave joint=new SpeechParts.Wave();Pcm single=null;
                for(SpeechParts p:parts){
                    if(gen!=generation||destroyed)throw new IOException("취소됨");
                    Pcm data;
                    if(md==2)data=local(p.text,p.lang,vc,sp,gen);
                    else if(md==1||p.lang.equals("en")){
                        try{data=googleRun(p.text,p.lang,sp,gen);}
                        catch(Exception ex){if(md==1||gen!=generation)throw ex;data=local(p.text,p.lang,vc,sp,gen);}
                    }else data=local(p.text,p.lang,vc,sp,gen);
                    labels.add(data.label);
                    if(parts.size()==1)single=data;else joint.append(data.bytes,data.rate,data.channels);
                }
                out=File.createTempFile("tone-preview-",".wav",getCacheDir());
                try(FileOutputStream f=new FileOutputStream(out)){f.write(single!=null?wave(single):joint.finish());}
                File ready=out;out=null;
                String used=String.join(" / ",labels)+" · 속도 "+sp+"% · 피치 "+pch+"%";
                ui.post(()->{if(destroyed||gen!=generation){ready.delete();busy=false;if(!destroyed)play.setEnabled(true);return;}busy=false;play.setEnabled(true);status.setText(used);playWave(ready,pch);});
            }catch(Exception e){ui.post(()->{busy=false;if(!destroyed){play.setEnabled(true);if(gen==generation)status.setText("합성 실패: "+e.getMessage());}});}
            finally{if(out!=null)out.delete();}
        });
    }
    private void applyPitch(MediaPlayer p,int percent){
        p.setPlaybackParams(new PlaybackParams().allowDefaults().setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL).setSpeed(1f).setPitch(percent/100f));
        if(Math.abs(p.getPlaybackParams().getPitch()-percent/100f)>0.025f)throw new IllegalStateException("피치 적용 확인 실패");
    }
    private void playWave(File f,int percent){
        cancelPlayback();playbackFile=f;
        try{
            MediaPlayer p=new MediaPlayer();player=p;
            p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            p.setDataSource(f.getAbsolutePath());
            p.setOnPreparedListener(x->{if(player!=x)return;try{applyPitch(x,percent);if(!x.isPlaying())x.start();}catch(Exception e){status.setText("현재 출력 장치에서 피치 적용 실패");cancelPlayback();}});
            p.setOnCompletionListener(x->{if(player==x)cancelPlayback();});
            p.setOnErrorListener((x,a,b)->{if(player==x){status.setText("재생 실패");cancelPlayback();}return true;});
            p.prepareAsync();
        }catch(Exception e){status.setText("재생 실패");cancelPlayback();}
    }
    private void cancelPlayback(){MediaPlayer p=player;player=null;if(p!=null)try{p.release();}catch(Exception ignored){}File f=playbackFile;playbackFile=null;if(f!=null)f.delete();}
    private void cancel(){generation++;cancelPlayback();if(google!=null)google.stop();CountDownLatch l=googleDone;if(l!=null)l.countDown();status.setText("중지");}
    @Override protected void onDestroy(){destroyed=true;generation++;ui.removeCallbacks(poll);cancelPlayback();if(google!=null){google.stop();google.shutdown();}CountDownLatch l=googleDone;if(l!=null)l.countDown();worker.shutdownNow();super.onDestroy();}
}
