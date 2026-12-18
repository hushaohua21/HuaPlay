// One owner serializes all calls to the raw API. No system network interfaces.
#define NO_SYS 1
#define LWIP_SOCKET 0
#define LWIP_NETCONN 0
#define LWIP_IPV4 0
#define LWIP_ARP 0
#define LWIP_ETHERNET 0
#define LWIP_IPV6 1
#define LWIP_IPV6_AUTOCONFIG 0
#define LWIP_IPV6_SEND_ROUTER_SOLICIT 0
#define LWIP_IPV6_DUP_DETECT_ATTEMPTS 0
#define LWIP_IPV6_MLD 1
#define LWIP_IPV6_REASS 0
#define LWIP_IPV6_FRAG 0
#define LWIP_IPV6_SCOPES 0
#define LWIP_ICMP 0
#define LWIP_DHCP 0
#define LWIP_DNS 0
#define LWIP_STATS 0
#define LWIP_TIMERS 1
#define LWIP_TCP 1
#define LWIP_UDP 1
#define MEM_ALIGNMENT 8
#define MEM_SIZE (2 * 1024 * 1024)
#define MEMP_NUM_TCP_PCB 28
#define MEMP_NUM_TCP_PCB_LISTEN 16
#define MEMP_NUM_TCP_SEG 512
#define MEMP_NUM_UDP_PCB 24
#define MEMP_NUM_PBUF 256
#define TCP_MSS 1440
#define TCP_WND (44 * TCP_MSS)
#define TCP_SND_BUF (32 * TCP_MSS)
#define TCP_SND_QUEUELEN 128
#define TCP_QUEUE_OOSEQ 1
#define TCP_OOSEQ_MAX_PBUFS 24
#define LWIP_TCP_TIMESTAMPS 0
#define LWIP_RANDOMIZE_INITIAL_LOCAL_PORTS 1

#define SYS_LIGHTWEIGHT_PROT 0
#define PBUF_POOL_SIZE 64
