#ifndef Y700_AFE_H
#define Y700_AFE_H
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif

enum { Y700_AFE_FRAME=320, Y700_AFE_METRICS=4 };
/* Stream-local state. Process each contiguous 20 ms period once. */
void *y700_afe_create(int channels, int suppress_db);
int y700_afe_process(void *state,const int16_t *input,int sample_count,
                     int16_t *mono,int16_t *raw,int32_t *metrics);
void y700_afe_destroy(void *state);

#ifdef __cplusplus
}
#endif
#endif
