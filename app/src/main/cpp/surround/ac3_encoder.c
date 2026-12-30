// SPDX-License-Identifier: GPL-3.0-or-later
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "aften.h"

enum {
    CHANNELS = 6,
    BITRATE_KBPS = 448,
    SAMPLE_RATE = 48000,
    PACKET_BYTES = (BITRATE_KBPS * 1000 * A52_SAMPLES_PER_FRAME) / (8 * SAMPLE_RATE)
};

typedef struct Encoder {
    AftenContext context;
    float pcm[CHANNELS * A52_SAMPLES_PER_FRAME];
    struct Encoder *next;
    jlong id;
} Encoder;

// Aften initializes shared lookup tables during open. Protect open, close and
// encode together in case an outgoing player overlaps a new one. No worker.
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static Encoder *encoders;
static jlong next_id;

JNIEXPORT jlong JNICALL
Java_com_prism_music_playback_Ac3Encoder_nativeCreate(JNIEnv *env, jobject self) {
    Encoder *encoder = calloc(1, sizeof(*encoder));
    if (!encoder) return 0;

    pthread_mutex_lock(&lock);
    AftenContext *c = &encoder->context;
    aften_set_defaults(c);
    c->system.n_threads = 1;
    c->verbose = 0;
    c->channels = CHANNELS;
    c->acmod = A52_ACMOD_3_2;
    c->lfe = 1;
    c->samplerate = SAMPLE_RATE;
    c->sample_format = A52_SAMPLE_FMT_FLT;
    c->params.bitrate = BITRATE_KBPS;
    if (aften_encode_init(c) != 0) {
        aften_encode_close(c);
        pthread_mutex_unlock(&lock);
        free(encoder);
        return 0;
    }
    jlong id = ++next_id;
    encoder->id = id;
    encoder->next = encoders;
    encoders = encoder;
    pthread_mutex_unlock(&lock);
    return id;
}

static float finite_sample(float value) {
    if (!isfinite(value)) return 0.0f;
    return value < -1.0f ? -1.0f : value > 1.0f ? 1.0f : value;
}

JNIEXPORT jint JNICALL
Java_com_prism_music_playback_Ac3Encoder_nativeEncode(
        JNIEnv *env, jobject self, jlong id, jobject samples, jobject packet) {
    if (!id || !samples || !packet ||
        (*env)->GetDirectBufferCapacity(env, samples) < (jlong)sizeof(((Encoder *)0)->pcm) ||
        (*env)->GetDirectBufferCapacity(env, packet) < A52_MAX_CODED_FRAME_SIZE) return -1;

    const void *input = (*env)->GetDirectBufferAddress(env, samples);
    unsigned char *output = (*env)->GetDirectBufferAddress(env, packet);
    if (!input || !output || (uintptr_t)output % _Alignof(uint32_t)) return -1;

    pthread_mutex_lock(&lock);
    Encoder *encoder = encoders;
    while (encoder && encoder->id != id) encoder = encoder->next;
    int result = -1;
    if (encoder) {
        // Direct buffers can be unaligned. Aften expects L C R Ls Rs LFE,
        // whereas the caller provides interleaved WAV order L R C LFE Ls Rs.
        float *pcm = encoder->pcm;
        memcpy(pcm, input, sizeof(encoder->pcm));
        for (int i = 0; i < A52_SAMPLES_PER_FRAME; i++, pcm += CHANNELS) {
            float right = pcm[1], lfe = pcm[3];
            pcm[0] = finite_sample(pcm[0]);
            pcm[1] = finite_sample(pcm[2]);
            pcm[2] = finite_sample(right);
            pcm[3] = finite_sample(pcm[4]);
            pcm[4] = finite_sample(pcm[5]);
            pcm[5] = finite_sample(lfe);
        }
        result = aften_encode_frame(&encoder->context, output, encoder->pcm, A52_SAMPLES_PER_FRAME);
    }
    pthread_mutex_unlock(&lock);
    return result == PACKET_BYTES ? result : -1;
}

JNIEXPORT void JNICALL
Java_com_prism_music_playback_Ac3Encoder_nativeRelease(JNIEnv *env, jobject self, jlong id) {
    pthread_mutex_lock(&lock);
    Encoder **link = &encoders;
    while (*link && (*link)->id != id) link = &(*link)->next;
    if (*link) {
        Encoder *encoder = *link;
        *link = encoder->next;
        aften_encode_close(&encoder->context);
        free(encoder);
    }
    pthread_mutex_unlock(&lock);
}
