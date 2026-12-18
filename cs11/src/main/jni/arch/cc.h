#pragma once
#include <stdlib.h>
#include <errno.h>
#include <arpa/inet.h>
#define LWIP_DONT_PROVIDE_BYTEORDER_FUNCTIONS 1
#define LWIP_RAND() arc4random()
