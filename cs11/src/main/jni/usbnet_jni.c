#include <jni.h>
#include "usbnet.h"
#define API(name) Java_com_shilapi_xcertplay_network_UsbNet_##name
JNIEXPORT jboolean JNICALL API(start)(JNIEnv *e, jobject o, jbyteArray addr) {
    uint8_t ip[16];
    if ((*e)->GetArrayLength(e, addr) != 16) return JNI_FALSE;
    (*e)->GetByteArrayRegion(e, addr, 0, 16, (jbyte *)ip);
    return usbnet_start(ip);
}
JNIEXPORT void JNICALL API(stop)(JNIEnv *e, jobject o) { usbnet_stop(); }
JNIEXPORT jint JNICALL API(bind)(JNIEnv *e, jobject o, jint kind, jint port, jint peer) {
    return usbnet_bind(kind, port, peer);
}
JNIEXPORT void JNICALL API(unbind)(JNIEnv *e, jobject o, jint kind, jint port) {
    usbnet_unbind(kind, port);
}
JNIEXPORT void JNICALL API(step)(JNIEnv *e, jobject o, jbyteArray frame, jint offset, jint length) {
    if (frame && length > 0 && length <= 1500 && offset >= 0 &&
        offset <= (*e)->GetArrayLength(e, frame) - length) {
        uint8_t buf[1500];
        (*e)->GetByteArrayRegion(e, frame, offset, length, (jbyte *)buf);
        usbnet_input(buf, length);
    }
    usbnet_poll();
}
JNIEXPORT jbyteArray JNICALL API(output)(JNIEnv *e, jobject o) {
    uint8_t buf[1500];
    int len = usbnet_output(buf);
    if (!len) return NULL;
    jbyteArray bytes = (*e)->NewByteArray(e, len);
    if (bytes) (*e)->SetByteArrayRegion(e, bytes, 0, len, (jbyte *)buf);
    return bytes;
}
