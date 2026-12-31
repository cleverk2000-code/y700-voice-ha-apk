package local.y700.sensevoice;
import java.util.*;
import java.nio.*;
public class SpeechPartsCheck {
 static void check(String text,String... expected){
   List<String> result=new ArrayList<>();
   for(SpeechParts part:SpeechParts.split(text))result.add(part.lang+"="+part.text);
   if(!result.equals(Arrays.asList(expected)))throw new AssertionError(result);
 }
 public static void main(String[] args) {
   check("Glimmer는 희미한 빛이에요.","en=Glimmer","ko=는 희미한 빛이에요.");
   check("영어로 I saw a glimmer of light. 라고 해요.","ko=영어로","en=I saw a glimmer of light.","ko=라고 해요.");
   check("Don't give up!","en=Don't give up!");
   check("비가 와요. 기온은 23도예요.","ko=비가 와요. 기온은 23도예요.");
   check("Let down의 뜻은 실망시키다야.","en=Let down","ko=의 뜻은 실망시키다야.");
   check("아리야, well-known 뜻은?","ko=아리야,","en=well-known","ko=뜻은?");
   check("I have 2 cats.","en=I have 2 cats.");
   check("...");
   SpeechParts.Wave w=new SpeechParts.Wave();
   for(int rate:new int[]{16000,24000,44100,48000})for(int ch:new int[]{1,2}){
     ByteBuffer b=ByteBuffer.allocate(rate*ch/5).order(ByteOrder.LITTLE_ENDIAN);
     while(b.hasRemaining())b.putShort((short)1000);
     w.append(b.array(),rate,ch);
   }
   ByteBuffer out=ByteBuffer.wrap(w.finish()).order(ByteOrder.LITTLE_ENDIAN);
   if(out.getInt(24)!=24000 || out.getInt(40)!=38400 ||out.capacity()!=38444)throw new AssertionError();
   for(int i=0;i<8;i++)if(out.getShort(44+4800*i)!=0||out.getShort(244+4800*i)!=1000||out.getShort(4842+4800*i)!=0)throw new AssertionError();
   System.out.println("8 segmentation checks + 8 PCM combinations OK");
 }
}
