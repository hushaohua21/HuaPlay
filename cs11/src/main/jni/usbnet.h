#pragma once
#include <stdint.h>
#include <stddef.h>

// Serialized by the owner of the NCM interface. All addresses are raw IPv6.
enum { USB_TCP, USB_UDP, USB_MIC };
int usbnet_start(const uint8_t address[16]);
void usbnet_stop(void);
void usbnet_input(const uint8_t *bytes, size_t length);
void usbnet_poll(void);
int usbnet_output(uint8_t *buf);
int usbnet_bind(int kind, int port, int peer_port);
void usbnet_unbind(int kind, int port);
