#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include "sonic.h"
extern int reply84_echo(void *,short *,const short *);
JNIEXPORT jint JNICALL Java_local_y700_sensevoice_WakeFrontEndNative_echo84(JNIEnv *e,jobject self,jlong h,jshortArray m,jshortArray r){
    if(!r)return reply84_echo((void*)(intptr_t)h,NULL,NULL);
    if(!m||(*e)->GetArrayLength(e,m)!=320||(*e)->GetArrayLength(e,r)!=320)return -1;
    short mic[320],ref[320];
    (*e)->GetShortArrayRegion(e,m,0,320,mic);(*e)->GetShortArrayRegion(e,r,0,320,ref);
    int v=reply84_echo((void*)(intptr_t)h,mic,ref);
    if(v>0)(*e)->SetShortArrayRegion(e,m,0,320,mic);
    return v;
}
JNIEXPORT jbyteArray JNICALL Java_local_y700_sensevoice_WakeFrontEndNative_pitch84(JNIEnv *e,jobject self,jbyteArray d,jint rate,jint pitch){
    int len=(*e)->GetArrayLength(e,d);
    if(len<4||len%4||len>16000000||pitch<85||pitch>125||rate<8000||rate>96000)return NULL;
    sonicStream s=sonicCreateStream(rate,2);
    if(!s)return NULL;
    jbyteArray out=NULL;short *buf=malloc(len*2);
    if(buf){
        (*e)->GetByteArrayRegion(e,d,0,len,(jbyte*)buf);
        sonicSetPitch(s,pitch*.01f);
        if(sonicWriteShortToStream(s,buf,len/4)&&sonicFlushStream(s)){
            int n=sonicSamplesAvailable(s);
            if(abs(n-len/4)<rate/10&&n>0&&n<=len/2&&sonicReadShortFromStream(s,buf,n)==n){
                out=(*e)->NewByteArray(e,n*4);
                if(out)(*e)->SetByteArrayRegion(e,out,0,n*4,(jbyte*)buf);
            }
        }
        free(buf);
    }
    sonicDestroyStream(s);return out;
}