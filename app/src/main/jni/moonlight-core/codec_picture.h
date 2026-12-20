#pragma once

// Complete picture data only. Ownership stays with the decoder thread until
// the synchronous Java submit call returns. Never expose a native pointer in Java.
#define BOX_PICTURE_TYPE (-1)
static __thread PDECODE_UNIT borrowedPicture;

// Validate the entire chain before writing a single byte. A decreasing byte
// budget also bounds traversal if a list fails to terminate.
static int boxPictureKind(PDECODE_UNIT unit) {
    if (!unit || unit->fullLength <= 0 || !unit->bufferList) return -1;
    int left = unit->fullLength;
    bool picturesOnly = true;
    for (PLENTRY p = unit->bufferList; p; p = p->next) {
        if (!p->data || p->length <= 0 || p->length > left) return -1;
        if (p->bufferType != BUFFER_TYPE_PICDATA) picturesOnly = false;
        left -= p->length;
    }
    return left ? -1 : picturesOnly ? 1 : 0;
}

// Returns 1 for a direct copy, 0 for a filled Java fallback, -1 on failure.
// CodecPicture checks position, limit and read-only state. Check the native
// capacity independently and use the same fallback if direct JNI is unsupported.
JNIEXPORT jint JNICALL
Java_com_limelight_nvstream_jni_CodecPicture_copy(JNIEnv* env, jclass cls, jobject buffer,
                                                  jint position, jint length, jbyteArray fallback) {
    (void)cls;
    PDECODE_UNIT unit = borrowedPicture;
    if (!unit || position < 0 || length <= 0 || unit->fullLength != length) return -1;
    borrowedPicture = NULL;
    if (buffer) {
        jlong size = (*env)->GetDirectBufferCapacity(env, buffer);
        if ((*env)->ExceptionCheck(env)) return -1;
        if (size >= 0 && (jlong)position + length > size) return -1;
        if (size >= 0) {
            unsigned char* dest = (*env)->GetDirectBufferAddress(env, buffer);
            if ((*env)->ExceptionCheck(env)) return -1;
            if (dest) {
                dest += position;
                for (PLENTRY p = unit->bufferList; p; p = p->next) {
                    memcpy(dest, p->data, (size_t)p->length);
                    dest += p->length;
                }
                return 1;
            }
        }
    }
    if (!fallback || (*env)->GetArrayLength(env, fallback) < length) return -1;
    int offset = 0;
    for (PLENTRY p = unit->bufferList; p; p = p->next) {
        (*env)->SetByteArrayRegion(env, fallback, offset, p->length, (const jbyte*)p->data);
        if ((*env)->ExceptionCheck(env)) return -1;
        offset += p->length;
    }
    return 0;
}
