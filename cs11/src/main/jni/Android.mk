LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := cs11usb
LOCAL_SRC_FILES := usb.c
LOCAL_CFLAGS := -Wall -Werror
include $(BUILD_SHARED_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := cs11net
LWIPDIR := $(LOCAL_PATH)/../../../build/native/lwip/src
include $(LWIPDIR)/Filelists.mk
LOCAL_C_INCLUDES := $(LOCAL_PATH) $(LWIPDIR)/include
LOCAL_SRC_FILES := usbnet.c usbnet_jni.c $(COREFILES) $(CORE6FILES)
LOCAL_CFLAGS := -std=gnu11 -fvisibility=hidden -Wall
include $(BUILD_SHARED_LIBRARY)
