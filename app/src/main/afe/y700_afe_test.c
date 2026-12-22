#include "y700_afe.h"
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

static uint32_t state=0x15cd14;
static int16_t noise(void){
  state=1664525*state+1013904223;
  return (int16_t)((int32_t)(state>>20)-2048);
}

int main(void){
  enum {N=Y700_AFE_FRAME};
  int16_t stereo[2*N]={0}, filtered[N]={0}, raw[N]={0};
  int32_t metrics[Y700_AFE_METRICS]={0};
  assert(!y700_afe_create(0,-15));
  assert(!y700_afe_create(3,-15));
  assert(!y700_afe_create(2,1));
  assert(!y700_afe_create(2,-31));
  for(int channels=1;channels<=2;channels++){
    void *afe=y700_afe_create(channels,-15);
    assert(afe);
    assert(!y700_afe_process(afe,stereo,N*channels-1,filtered,raw,metrics));
    assert(!y700_afe_process(afe,stereo,N*channels,filtered,filtered,metrics));
    for(int i=0;i<60;i++){
      assert(y700_afe_process(afe,stereo,N*channels,filtered,raw,metrics));
      for(int j=0;j<N;j++)assert(filtered[j]==0&&raw[j]==0);
      assert(metrics[0]<channels && metrics[3]==0);
    }
    int64_t input=0,output=0;
    for(int frame=0;frame<400;frame++){
      for(int i=0;i<N*channels;i++)stereo[i]=noise();
      assert(y700_afe_process(afe,stereo,N*channels,filtered,raw,metrics));
      assert(metrics[0]>=0&&metrics[0]<channels);
      assert(metrics[1]>=0&&metrics[1]<=100);
      if(frame>30)for(int i=0;i<N;i++){
        input+=(int32_t)raw[i]*raw[i];
        output+=(int32_t)filtered[i]*filtered[i];
      }
    }
    assert(input>0&&output>0&&output<input/2);
    y700_afe_destroy(afe);
    memset(stereo,0,sizeof(stereo));
  }
  void *adaptive=y700_afe_create(2,0);
  assert(adaptive);
  for(int i=0;i<10;i++){
    for(int j=0;j<N*2;j++)stereo[j]=noise();
    assert(y700_afe_process(adaptive,stereo,N*2,filtered,raw,metrics));
    assert(!memcmp(filtered,raw,sizeof(raw)));
  }
  y700_afe_destroy(adaptive);
  y700_afe_destroy(NULL);
  puts("Y700 portable AFE smoke: mono/stereo, noise power, silence, validation and raw mode passed.");
  return 0;
}
