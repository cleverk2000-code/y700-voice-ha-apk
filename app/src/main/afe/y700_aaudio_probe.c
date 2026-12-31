#include <jni.h>
#include <aaudio/AAudio.h>
#include <dlfcn.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>

// Public AAudio API only. Newer API symbols are resolved dynamically so the
// rest of the same APK remains installable on its existing API-26 minimum.
// No audio is retained or exported: only scalar aggregate counters.
enum { WARM_FRAMES=7680, TEST_FRAMES=691200, STATS=22 };
typedef int32_t (*stream_query)(AAudioStream *);
typedef void (*set_preset)(AAudioStreamBuilder *, aaudio_input_preset_t);
typedef void (*set_mask)(AAudioStreamBuilder *, aaudio_channel_mask_t);

typedef struct {
    void *api;
    AAudioStream *stream;
    stream_query hardware_channels, hardware_rate, hardware_format, input_preset, session_id;
    atomic_int error;
    atomic_uint_fast64_t seen, count, diff, left, right, callbacks;
    atomic_int_fast64_t cross;
} Probe;

static aaudio_data_callback_result_t on_data(AAudioStream *stream, void *user,
                                            void *audio, int32_t frames) {
    (void)stream;
    Probe *p=(Probe*)user;
    if(!p || !audio || frames<=0) return AAUDIO_CALLBACK_RESULT_CONTINUE;
    const int16_t *pcm=(const int16_t*)audio;
    uint64_t begin=atomic_fetch_add(&p->seen,(uint64_t)frames);
    uint64_t end=begin+(uint64_t)frames;
    uint64_t lo=begin<WARM_FRAMES?WARM_FRAMES:begin;
    uint64_t hi=end>WARM_FRAMES+TEST_FRAMES?WARM_FRAMES+TEST_FRAMES:end;
    uint64_t dl=0,dr=0,ne=0;
    int64_t xy=0;
    if(hi>lo) {
        for(uint64_t i=lo;i<hi;i++) {
            uint64_t j=(i-begin)*2;
            int64_t l=pcm[j],r=pcm[j+1];
            dl+=(uint64_t)(l*l);dr+=(uint64_t)(r*r);xy+=l*r;ne+=(l!=r);
        }
        atomic_fetch_add(&p->left,dl);atomic_fetch_add(&p->right,dr);
        atomic_fetch_add(&p->cross,xy);atomic_fetch_add(&p->diff,ne);
        atomic_fetch_add(&p->count,hi-lo);
    }
    atomic_fetch_add(&p->callbacks,1);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}
static void on_error(AAudioStream *stream,void *user,aaudio_result_t error) {
    (void)stream;
    Probe *p=(Probe*)user;
    if(p) atomic_store(&p->error,error);
}
static void destroy(Probe *p) {
    if(!p)return;
    if(p->stream) {
        AAudioStream_requestStop(p->stream);
        AAudioStream_close(p->stream);
    }
    if(p->api)dlclose(p->api);
    free(p);
}
JNIEXPORT jlong JNICALL Java_local_y700_sensevoice_AAudioMicProbe_open
  (JNIEnv *env,jclass clazz,jint low_latency,jint device,jint preset){
    (void)env;(void)clazz;
    Probe *p=(Probe*)calloc(1,sizeof(*p));
    if(!p)return AAUDIO_ERROR_NO_MEMORY;
    atomic_init(&p->error,0);
    atomic_init(&p->seen,0);atomic_init(&p->count,0);atomic_init(&p->diff,0);
    atomic_init(&p->left,0);atomic_init(&p->right,0);atomic_init(&p->cross,0);
    atomic_init(&p->callbacks,0);
    p->api=dlopen("libaaudio.so",RTLD_NOW|RTLD_LOCAL);
    if(!p->api){destroy(p);return AAUDIO_ERROR_UNIMPLEMENTED;}
    set_preset input=(set_preset)dlsym(p->api,"AAudioStreamBuilder_setInputPreset");
    set_mask mask=(set_mask)dlsym(p->api,"AAudioStreamBuilder_setChannelMask");
    p->hardware_channels=(stream_query)dlsym(p->api,"AAudioStream_getHardwareChannelCount");
    p->hardware_rate=(stream_query)dlsym(p->api,"AAudioStream_getHardwareSampleRate");
    p->hardware_format=(stream_query)dlsym(p->api,"AAudioStream_getHardwareFormat");
    p->input_preset=(stream_query)dlsym(p->api,"AAudioStream_getInputPreset");
    p->session_id=(stream_query)dlsym(p->api,"AAudioStream_getSessionId");
    if(!input||!mask||!p->hardware_channels||!p->hardware_rate||!p->hardware_format||
       !p->input_preset||!p->session_id){destroy(p);return AAUDIO_ERROR_UNIMPLEMENTED;}
    AAudioStreamBuilder *b=NULL;
    aaudio_result_t rc=AAudio_createStreamBuilder(&b);
    if(rc!=AAUDIO_OK){destroy(p);return rc;}
    AAudioStreamBuilder_setDirection(b,AAUDIO_DIRECTION_INPUT);
    AAudioStreamBuilder_setSharingMode(b,AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setPerformanceMode(b,low_latency?
        AAUDIO_PERFORMANCE_MODE_LOW_LATENCY:AAUDIO_PERFORMANCE_MODE_NONE);
    AAudioStreamBuilder_setSampleRate(b,48000);
    AAudioStreamBuilder_setFormat(b,AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setChannelCount(b,2);
    mask(b,AAUDIO_CHANNEL_STEREO);
    input(b,(aaudio_input_preset_t)preset);
    if(device>0)AAudioStreamBuilder_setDeviceId(b,device);
    // Default no session is intentional: allocating an effect session can
    // exclude low-latency/MMAP paths. Nothing changes system audio settings.
    AAudioStreamBuilder_setDataCallback(b,on_data,p);
    AAudioStreamBuilder_setErrorCallback(b,on_error,p);
    rc=AAudioStreamBuilder_openStream(b,&p->stream);
    AAudioStreamBuilder_delete(b);
    if(rc!=AAUDIO_OK){destroy(p);return rc;}
    if(AAudioStream_getDirection(p->stream)!=AAUDIO_DIRECTION_INPUT||
       AAudioStream_getFormat(p->stream)!=AAUDIO_FORMAT_PCM_I16||
       AAudioStream_getSampleRate(p->stream)!=48000||
       AAudioStream_getChannelCount(p->stream)!=2){
        destroy(p);return AAUDIO_ERROR_INVALID_FORMAT;
    }
    rc=AAudioStream_requestStart(p->stream);
    if(rc!=AAUDIO_OK){destroy(p);return rc;}
    return (jlong)(intptr_t)p;
}
JNIEXPORT jlongArray JNICALL Java_local_y700_sensevoice_AAudioMicProbe_stats
  (JNIEnv *env,jclass clazz,jlong handle){
    (void)clazz;
    Probe *p=(Probe*)(intptr_t)handle;
    if(!p||!p->stream)return NULL;
    AAudioStream *s=p->stream;
    jlong metrics[STATS]={
        (jlong)atomic_load(&p->count),(jlong)atomic_load(&p->diff),
        (jlong)atomic_load(&p->left),(jlong)atomic_load(&p->right),(jlong)atomic_load(&p->cross),
        p->hardware_channels(s),p->hardware_rate(s),p->hardware_format(s),
        AAudioStream_getChannelCount(s),AAudioStream_getSampleRate(s),AAudioStream_getFormat(s),
        AAudioStream_getPerformanceMode(s),AAudioStream_getSharingMode(s),AAudioStream_getDeviceId(s),
        p->input_preset(s),AAudioStream_getXRunCount(s),AAudioStream_getState(s),
        atomic_load(&p->error),(jlong)atomic_load(&p->callbacks),AAudioStream_getFramesPerBurst(s),
        AAudioStream_getBufferCapacityInFrames(s),p->session_id(s)
    };
    jlongArray a=(*env)->NewLongArray(env,STATS);
    if(a)(*env)->SetLongArrayRegion(env,a,0,STATS,metrics);
    return a;
}
JNIEXPORT void JNICALL Java_local_y700_sensevoice_AAudioMicProbe_close
  (JNIEnv *env,jclass clazz,jlong handle){
    (void)env;(void)clazz;
    if(handle>0)destroy((Probe*)(intptr_t)handle);
}
