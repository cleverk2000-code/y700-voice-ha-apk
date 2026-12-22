#include <jni.h>
#include <stdint.h>
#include "y700_afe.h"

JNIEXPORT jlong JNICALL Java_local_y700_sensevoice_WakeFrontEndNative_create
  (JNIEnv *env,jobject self,jint channels,jint suppression){
    (void)env;(void)self;
    return (jlong)(intptr_t)y700_afe_create(channels,suppression);
}
JNIEXPORT jboolean JNICALL Java_local_y700_sensevoice_WakeFrontEndNative_process
  (JNIEnv *env,jobject self,jlong handle,jshortArray source,jshortArray output,jintArray stats){
    (void)self;
    if(!handle||!source||!output||!stats)return JNI_FALSE;
    jsize n=(*env)->GetArrayLength(env,source);
    if((n!=Y700_AFE_FRAME&&n!=2*Y700_AFE_FRAME)||
       (*env)->GetArrayLength(env,output)!=Y700_AFE_FRAME||
       (*env)->GetArrayLength(env,stats)!=Y700_AFE_METRICS)return JNI_FALSE;
    jshort input[2*Y700_AFE_FRAME], out[Y700_AFE_FRAME], raw[Y700_AFE_FRAME];
    jint metrics[Y700_AFE_METRICS]={0};
    (*env)->GetShortArrayRegion(env,source,0,n,input);
    if((*env)->ExceptionCheck(env))return JNI_FALSE;
    if(!y700_afe_process((void*)(intptr_t)handle,input,n,out,raw,metrics))return JNI_FALSE;
    (*env)->SetShortArrayRegion(env,output,0,Y700_AFE_FRAME,out);
    if((*env)->ExceptionCheck(env))return JNI_FALSE;
    (*env)->SetIntArrayRegion(env,stats,0,Y700_AFE_METRICS,metrics);
    return (*env)->ExceptionCheck(env)?JNI_FALSE:JNI_TRUE;
}
JNIEXPORT void JNICALL Java_local_y700_sensevoice_WakeFrontEndNative_destroy
  (JNIEnv *env,jobject self,jlong handle){
    (void)env;(void)self;
    y700_afe_destroy((void*)(intptr_t)handle);
}
