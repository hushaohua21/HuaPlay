#include <jni.h>
#include <sys/ioctl.h>
#include <linux/usbdevice_fs.h>
#include <fcntl.h>
#include <errno.h>

// All descriptors belong to the caller. Only operate on Android's already-authorized handles.
JNIEXPORT jint JNICALL Java_com_shilapi_xcertplay_transport_KitKatUsb_configure(
        JNIEnv *env, jobject self, jint fd, jint config) {
    unsigned int value = config;
    return ioctl(fd, USBDEVFS_SETCONFIGURATION, &value) < 0 ? errno : 0;
}

JNIEXPORT jint JNICALL Java_com_shilapi_xcertplay_transport_KitKatUsb_select(
        JNIEnv *env, jobject self, jint fd, jint interface, jint alternate) {
    struct usbdevfs_setinterface value = { interface, alternate };
    return ioctl(fd, USBDEVFS_SETINTERFACE, &value) < 0 ? errno : 0;
}

JNIEXPORT jboolean JNICALL Java_com_shilapi_xcertplay_transport_KitKatUsb_blocking(
        JNIEnv *env, jobject self, jint fd) {
    int flags = fcntl(fd, F_GETFL);
    return flags >= 0 && fcntl(fd, F_SETFL, flags & ~O_NONBLOCK) == 0;
}
