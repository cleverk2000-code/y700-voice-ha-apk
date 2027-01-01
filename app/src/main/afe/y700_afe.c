#include "y700_afe.h"
#include <math.h>
#include <speex/speex_echo.h>
#include <stdlib.h>
#include <string.h>
#include <speex/speex_preprocess.h>

#define N Y700_AFE_FRAME
#define EVIDENCE_MASK UINT64_C(0x0000ffffffffffff)

typedef struct {
    SpeexEchoState *echo;
    int channels, suppress_db, selected, initialized, vote, hold;
    float smooth[2];
    uint64_t evidence[2];
    SpeexPreprocessState *pre[2];
    int16_t work[2][N];
    int32_t ps[N], noise[N];
} FrontEnd;

typedef struct { float snr, rms; int probability; } Quality;
static int clamp_i(int x,int l,int h) { return x<l?l:x>h?h:x; }
static float clamp_f(float x,float l,float h) { return x<l?l:x>h?h:x; }

void y700_afe_destroy(void *opaque) {
    FrontEnd *s=opaque;
    if(!s)return;
    for(int c=0;c<s->channels;c++)if(s->pre[c])speex_preprocess_state_destroy(s->pre[c]);
    if(s->echo)speex_echo_state_destroy(s->echo);
    memset(s,0,sizeof(*s));
    free(s);
}

void *y700_afe_create(int channels,int suppress_db) {
    if((channels!=1&&channels!=2)||suppress_db>0||suppress_db<-30)return NULL;
    FrontEnd *s=calloc(1,sizeof(*s));
    if(!s)return NULL;
    s->channels=channels;
    s->suppress_db=suppress_db;
    int denoise=suppress_db<0, agc=0;
    for(int c=0;c<channels;c++){
        s->pre[c]=speex_preprocess_state_init(N,16000);
        int size=0;
        if(!s->pre[c]||
           speex_preprocess_ctl(s->pre[c],SPEEX_PREPROCESS_SET_DENOISE,&denoise)||
           speex_preprocess_ctl(s->pre[c],SPEEX_PREPROCESS_SET_AGC,&agc)||
           speex_preprocess_ctl(s->pre[c],SPEEX_PREPROCESS_SET_NOISE_SUPPRESS,&suppress_db)||
           speex_preprocess_ctl(s->pre[c],SPEEX_PREPROCESS_GET_PSD_SIZE,&size)||size!=N||
           speex_preprocess_ctl(s->pre[c],SPEEX_PREPROCESS_GET_NOISE_PSD_SIZE,&size)||size!=N){
            y700_afe_destroy(s);
            return NULL;
        }
    }
    return s;
}

static Quality analyze(FrontEnd *s,const int16_t *input,int c) {
    double energy=0, signal=1, noise=1;
    int probability=0;
    for(int i=0;i<N;i++){
        int16_t v=input[i*s->channels+c];
        s->work[c][i]=v;
        energy+=(double)v*v;
    }
    speex_preprocess_run(s->pre[c],s->work[c]);
    speex_preprocess_ctl(s->pre[c],SPEEX_PREPROCESS_GET_PROB,&probability);
    speex_preprocess_ctl(s->pre[c],SPEEX_PREPROCESS_GET_PSD,s->ps);
    speex_preprocess_ctl(s->pre[c],SPEEX_PREPROCESS_GET_NOISE_PSD,s->noise);
    /* Speech-band power and noise come from the same Speex estimator in both channels. */
    for(int i=6;i<=160;i++){
        if(s->ps[i]>0)signal+=s->ps[i];
        if(s->noise[i]>0)noise+=s->noise[i];
    }
    Quality q={clamp_f((float)(10*log10(signal/noise)),-20,35),
               (float)sqrt(energy/N),clamp_i(probability,0,100)};
    return q;
}

int y700_afe_process(void *opaque,const int16_t *input,int sample_count,
                     int16_t *mono,int16_t *raw,int32_t *metrics) {
    FrontEnd *s=opaque;
    if(!s||!input||!mono||!raw||!metrics||sample_count!=N*s->channels||mono==raw||
       input==mono||input==raw)return 0;
    Quality q[2]={{0}};
    int before=s->selected;
    for(int c=0;c<s->channels;c++){
        q[c]=analyze(s,input,c);
        /* Fast suppression may report speech likelihood even at a silent input.
         * Treat it as corroboration only if duration and actual input agree. */
        int voiced=q[c].rms>=18&&q[c].probability>=55&&q[c].snr>=3;
        s->evidence[c]=((s->evidence[c]<<1)|(uint64_t)voiced)&EVIDENCE_MASK;
        float score=q[c].rms<8?-20:q[c].snr;
        s->smooth[c]=s->initialized?0.84f*s->smooth[c]+0.16f*score:score;
    }
    s->initialized=1;
    if(s->channels==2){
        int other=1-s->selected;
        float advantage=s->smooth[other]-s->smooth[s->selected];
        int better=(advantage>=4.0f&&q[other].probability>=50)||
                   (q[s->selected].rms<8&&q[other].rms>=24&&q[other].probability>=45);
        if(s->hold>0){s->hold--;s->vote=0;}
        else if(better){
            if(++s->vote>=6){s->selected=other;s->vote=0;s->hold=25;}
        }else s->vote=0;
    }
    int c=s->selected;
    for(int i=0;i<N;i++){
        int n=input[i*s->channels+c];
        int d=s->suppress_db?s->work[c][i]:n;
        /* 5 ms ramp at changeover only. No fixed averaging or delay-and-sum. */
        if(c!=before&&i<80){
            n=(n*i+(int)input[i*s->channels+before]*(80-i))/80;
            int former=s->suppress_db?s->work[before][i]:input[i*s->channels+before];
            d=(d*i+former*(80-i))/80;
        }
        raw[i]=(int16_t)n;
        mono[i]=(int16_t)d;
    }
    metrics[0]=c;
    metrics[1]=q[c].probability;
    metrics[2]=(int32_t)lroundf(10*q[c].snr);
    /* 80 ms corroboration within 960 ms. Not an independent wake-word hit. */
    metrics[3]=__builtin_popcountll(s->evidence[c])>=4;
    return 1;
}

/* 16 kHz linear audio; caller runs analyze/preprocess next, once only. */
int reply84_echo(void *opaque,short *mic,const short *ref) {
    FrontEnd *s=opaque;
    if(!s||s->channels!=1)return -1;
    if(!ref){
        if(s->echo){
            speex_preprocess_ctl(s->pre[0],SPEEX_PREPROCESS_SET_ECHO_STATE,NULL);
            speex_echo_state_destroy(s->echo);s->echo=NULL;
        }
        return 0;
    }
    if(!s->echo){
        int hz=16000;
        s->echo=speex_echo_state_init(N,2560);
        if(!s->echo||speex_echo_ctl(s->echo,SPEEX_ECHO_SET_SAMPLING_RATE,&hz)||
           speex_preprocess_ctl(s->pre[0],SPEEX_PREPROCESS_SET_ECHO_STATE,s->echo)){
            reply84_echo(s,NULL,NULL);return -1;
        }
    }
    short out[N];double before=1,after=1;
    speex_echo_cancellation(s->echo,mic,ref,out);
    for(int i=0;i<N;i++){before+=(double)mic[i]*mic[i];after+=(double)out[i]*out[i];}
    if(after>before*4+N*400)return -1;
    memcpy(mic,out,sizeof(out));
    return 10000+(int)(100*log10(before/after));
}
