package local.y700.sensevoice;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Offline language runs and a common PCM format for Voice and BOX. */
public final class SpeechParts {
    public final String lang, text;
    private SpeechParts(String lang, String text) { this.lang=lang; this.text=text; }
    private static final Pattern WORD = Pattern.compile("[A-Za-z]+(?:['’.-][A-Za-z]+)*|[가-힣ㄱ-ㆎᄀ-ᇿ]+|[0-9]+(?:[.,:][0-9]+)*");
    private static final Pattern UNIT = Pattern.compile("^(?:도|시|분|초|살|개|명|년|월|일|원|퍼센트|번|층|쪽|미터|킬로|센티|시간|마리|점|단계|개씩|배|℃|%|㎜).*");
    public static List<SpeechParts> split(String text) {
        ArrayList<SpeechParts> parts=new ArrayList<>();
        Matcher m=WORD.matcher(text);
        String lang=null;
        int start=0;
        while(m.find()){
            char c=m.group().charAt(0);
            String next;
            if(c>='0' && c<='9'){
                String tail=text.substring(m.end()).trim();
                if(UNIT.matcher(tail).matches()) next="ko";
                else if(lang!=null) next=lang;
                else next=tail.matches("[a-zA-Z].*")?"en":"ko";
            }else next=c<128?"en":"ko";
            if(lang!=null && !next.equals(lang)){
                String segment=text.substring(start,m.start()).trim();
                if(!segment.isEmpty()) parts.add(new SpeechParts(lang,segment));
                start=m.start();
            }
            lang=next;
        }
        if(lang!=null) parts.add(new SpeechParts(lang,text.substring(start).trim()));
        return parts;
    }
    public static final class Wave {
        private static final int RATE=24000;
        private final ByteArrayOutputStream samples=new ByteArrayOutputStream();
        private static int sample(ByteBuffer b,int index,int channels) {
            int pos=index*2*channels, a=b.getShort(pos);
            return channels==1?a:(a+b.getShort(pos+2))/2;
        }
        public void append(byte[] data,int rate,int channels) {
            if(channels<1||channels>2||rate<8000||rate>96000||data.length==0||data.length%(2*channels)!=0)
                throw new IllegalArgumentException();
            ByteBuffer b=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int first=0,last=data.length/(2*channels)-1;
            // Trim only excessive boundary silence. Keep a short margin for soft consonants.
            while(first<last && Math.abs(sample(b,first,channels))<48) first++;
            if(first==last && Math.abs(sample(b,last,channels))<48) throw new IllegalArgumentException();
            while(last>first && Math.abs(sample(b,last,channels))<48) last--;
            first=Math.max(0,first-rate/80);
            last=Math.min(data.length/(2*channels)-1,last+rate/80);
            int n=(int)(((long)(last-first+1)*RATE+rate-1)/rate);
            if(n>(15999956-samples.size())/2) throw new IllegalArgumentException();
            ByteBuffer out=ByteBuffer.allocate(2*n).order(ByteOrder.LITTLE_ENDIAN);
            for(int i=0;i<n;i++){
                long t=(long)i*rate;
                int j=first+(int)(t/RATE), f=(int)(t%RATE);
                int a=sample(b,j,channels), z=sample(b,Math.min(last,j+1),channels);
                int value=a+(z-a)*f/RATE;
                int fade=Math.min(72,Math.min(i,n-1-i));
                out.putShort((short)(value*fade/72));
            }
            samples.write(out.array(),0,out.capacity());
        }
        public byte[] finish() {
            int n=samples.size();
            if(n==0) throw new IllegalStateException();
            ByteBuffer out=ByteBuffer.allocate(n+44).order(ByteOrder.LITTLE_ENDIAN);
            out.putInt(0x46464952).putInt(n+36).putInt(0x45564157).putInt(0x20746d66).putInt(16);
            out.putShort((short)1).putShort((short)1).putInt(RATE).putInt(RATE*2);
            out.putShort((short)2).putShort((short)16).putInt(0x61746164).putInt(n);
            out.put(samples.toByteArray());
            return out.array();
        }
    }
}
