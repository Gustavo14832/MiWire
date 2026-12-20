#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <Limelight.h>
#define PARTIAL_KIND_NONE 0
#define PARTIAL_KIND_LOST 1
#define PARTIAL_KIND_CUT 2
static JavaVM* JVM;
static JNIEnv* J;
static jclass GlobalBridgeClass;
static jmethodID BridgeDrSubmitDecodeUnitMethod;
static jbyteArray DecodedFrameBuffer;
static bool VideoThreadPrioritySet = true;
static bool BoxPictureEnabled;
static JNIEnv* GetThreadEnv(void) { return J; }
static void RaiseCurrentThreadPriority(int unused) { (void)unused; }
#include "codec_picture.h"
#include "submit.inc"

JNIEXPORT jint JNICALL Java_com_limelight_nvstream_jni_PictureBench_submit(
    JNIEnv* env, jclass cls, jbyteArray bytes, jint chunk, jint variant, jboolean enabled) {
    J = env;
    (*env)->GetJavaVM(env, &JVM);
    GlobalBridgeClass=cls;
    BoxPictureEnabled=enabled;
    BridgeDrSubmitDecodeUnitMethod=(*env)->GetStaticMethodID(env,cls,"picture","([BIIIICJJJ[I[II)I");
    if (!BridgeDrSubmitDecodeUnitMethod) return -1;
    int n=(*env)->GetArrayLength(env,bytes);
    if (n<=0 || chunk<=0) return -1;
    int count=(n-1)/chunk+1;
    char* raw=malloc(n);
    LENTRY* entries=calloc(count,sizeof(*entries));
    if (!entries || !raw) abort();
    (*env)->GetByteArrayRegion(env,bytes,0,n,(jbyte*)raw);
    for(int i=0; i<count; i++) {
        int left=n-i*chunk;
        entries[i].data=raw+i*chunk;
        entries[i].length=left<chunk?left:chunk;
        entries[i].bufferType=BUFFER_TYPE_PICDATA;
        entries[i].next=i+1<count?&entries[i+1]:NULL;
    }
    DECODE_UNIT u={0};
    u.bufferList=entries;u.frameNumber=777;u.fullLength=n;
    u.receiveTimeUs=100;u.enqueueTimeUs=200;u.presentationTimeUs=123456;u.frameHostProcessingLatency=35;
    u.frameType=variant==1?FRAME_TYPE_IDR:FRAME_TYPE_PFRAME;
    u.partialFrame=variant==2;
    if(variant==3) u.fullLength--;
    if(variant==4) u.fullLength++;
    if(variant==5) entries[0].length=0;
    if(variant==6) entries[count-1].data=NULL;
    if (!DecodedFrameBuffer) {
        jbyteArray initial=(*env)->NewByteArray(env,1048576);
        DecodedFrameBuffer=(*env)->NewGlobalRef(env,initial);
    }
    int result=BridgeDrSubmitDecodeUnit(&u);
    free(entries);free(raw);
    return result;
}
