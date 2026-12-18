// A single, private IPv6 endpoint for the attached iPhone. No IP forwarding.
// Only ports allocated by the AirPlay session are published on USB.
#include "usbnet.h"
#include <unistd.h>
#include <time.h>
#include <fcntl.h>
#include <sys/socket.h>
#include <netinet/tcp.h>
#include <string.h>
#undef TCP_MSS
#include "lwip/init.h"
#include "lwip/netif.h"
#include "lwip/ip6.h"
#include "lwip/mld6.h"
#include "lwip/tcp.h"
#include "lwip/udp.h"
#include "lwip/timeouts.h"

#define COUNT(a) (sizeof(a) / sizeof((a)[0]))
#define MTU 1500
#ifndef MSG_NOSIGNAL
#define MSG_NOSIGNAL 0
#endif

static struct netif nic;
static ip_addr_t local, peer;
static int initialized, running;
static struct { uint16_t len; uint8_t data[MTU]; } packets[96];
static unsigned head, queued;

struct binding {
    int kind, port, fd, peer_port, relay_port;
    struct tcp_pcb *listener;
    struct udp_pcb *udp;
};
struct flow {
    struct tcp_pcb *tcp;
    int fd, connecting, eof;
    struct pbuf *pending;
    uint16_t offset;
};
static struct binding bindings[36];
static struct flow flows[20];

u32_t sys_now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (u32_t)t.tv_sec * 1000u + t.tv_nsec / 1000000;
}

static err_t output(struct netif *n, struct pbuf *p, const ip6_addr_t *dest) {
    if (!running || p->tot_len > MTU || queued == COUNT(packets)) return ERR_MEM;
    unsigned slot = (head + queued++) % COUNT(packets);
    packets[slot].len = pbuf_copy_partial(p, packets[slot].data, p->tot_len, 0);
    return ERR_OK;
}

static err_t configure(struct netif *n) {
    n->name[0] = 'u';
    n->name[1] = 's';
    n->mtu = MTU;
    n->flags |= NETIF_FLAG_MLD6;
    n->output_ip6 = output;
    return ERR_OK;
}

int usbnet_output(uint8_t *buf) {
    if (!queued) return 0;
    int len = packets[head].len;
    memcpy(buf, packets[head].data, len);
    head = (head + 1) % COUNT(packets);
    queued--;
    return len;
}

void usbnet_input(const uint8_t *bytes, size_t length) {
    if (!running || length < 40 || length > MTU || bytes[0] >> 4 != 6 ||
        bytes[8] != 0xfe || (bytes[9] & 0xc0) != 0x80 ||
        memcmp(bytes + 24, local.addr, 16) ||
        (!ip_addr_isany(&peer) && memcmp(bytes + 8, peer.addr, 16))) return;
    struct pbuf *p = pbuf_alloc(PBUF_RAW, length, PBUF_RAM);
    if (!p) return;
    pbuf_take(p, bytes, length);
    if (ip6_input(p, &nic) != ERR_OK) pbuf_free(p);
}

static struct sockaddr_in6 loopback(int port) {
    struct sockaddr_in6 addr = {0};
    addr.sin6_family = AF_INET6;
    addr.sin6_addr = in6addr_loopback;
    addr.sin6_port = htons(port);
    return addr;
}

static int local_socket(int type) {
    int fd = socket(AF_INET6, type, 0);
    if (fd < 0) return -1;
    if (fcntl(fd, F_SETFL, O_NONBLOCK) < 0) { close(fd); return -1; }
    fcntl(fd, F_SETFD, FD_CLOEXEC);
#ifdef SO_NOSIGPIPE
    int on = 1;
    setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &on, sizeof(on));
#endif
    return fd;
}

static void release_flow(void *arg, err_t error) {
    struct flow *f = arg;
    close(f->fd);
    if (f->pending) pbuf_free(f->pending);
    memset(f, 0, sizeof(*f));
}

static void finish(struct flow *f, int reset) {
    struct tcp_pcb *tcp = f->tcp;
    tcp_arg(tcp, NULL);
    tcp_err(tcp, NULL);
    tcp_recv(tcp, NULL);
    if (reset || tcp_close(tcp) != ERR_OK) tcp_abort(tcp);
    release_flow(f, ERR_OK);
}

static err_t receive_tcp(void *arg, struct tcp_pcb *tcp, struct pbuf *p, err_t err) {
    struct flow *f = arg;
    if (!p) { f->eof = 1; return ERR_OK; }
    // Keep the receive window bounded until the Java reader has drained this data.
    if (f->pending) return ERR_MEM;
    f->pending = p;
    return ERR_OK;
}

static err_t accept_usb(void *arg, struct tcp_pcb *tcp, err_t err) {
    const struct binding *b = arg;
    if (!tcp || err != ERR_OK) return ERR_VAL;
    for (unsigned i = 0; i < COUNT(flows); i++) {
        struct flow *f = &flows[i];
        if (f->tcp) continue;
        int fd = local_socket(SOCK_STREAM);
        if (fd < 0) break;
        int on = 1;
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &on, sizeof(on));
        struct sockaddr_in6 a = loopback(b->port);
        int rc = connect(fd, (struct sockaddr *)&a, sizeof(a));
        if (rc && errno != EINPROGRESS) { close(fd); break; }
        f->fd = fd;
        f->connecting = rc != 0;
        f->tcp = tcp;
        peer = tcp->remote_ip;
        tcp_arg(tcp, f);
        tcp_err(tcp, release_flow);
        tcp_recv(tcp, receive_tcp);
        tcp_nagle_disable(tcp);
        return ERR_OK;
    }
    tcp_abort(tcp);
    return ERR_ABRT;
}

static int transient(void) {
    return errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR;
}

static void pump_tcp(struct flow *f) {
    if (f->connecting) {
        struct sockaddr_in6 a;
        socklen_t len = sizeof(a);
        if (getpeername(f->fd, (struct sockaddr *)&a, &len)) {
            int err = 0;
            len = sizeof(err);
            if (getsockopt(f->fd, SOL_SOCKET, SO_ERROR, &err, &len) || err) finish(f, 1);
            return;
        }
        f->connecting = 0;
    }
    uint8_t buf[16384];
    if (f->pending) {
        int n = pbuf_copy_partial(f->pending, buf, sizeof(buf), f->offset);
        int sent = send(f->fd, buf, n, MSG_NOSIGNAL);
        if (sent < 0) { if (!transient()) finish(f, 1); return; }
        tcp_recved(f->tcp, sent);
        f->offset += sent;
        if (f->offset == f->pending->tot_len) {
            pbuf_free(f->pending);
            f->pending = NULL;
            f->offset = 0;
        }
    }
    if (f->eof && !f->pending) { shutdown(f->fd, SHUT_WR); f->eof = 0; }
    int limit = LWIP_MIN(tcp_sndbuf(f->tcp), sizeof(buf));
    if (!limit) return;
    // Keep bytes in the kernel until lwIP has accepted a copy, even under memory pressure.
    int got = recv(f->fd, buf, limit, MSG_PEEK);
    if (got < 0) { if (!transient()) finish(f, 1); return; }
    if (!got) { finish(f, 0); return; }
    err_t rc = tcp_write(f->tcp, buf, got, TCP_WRITE_FLAG_COPY);
    if (rc == ERR_MEM) return;
    if (rc != ERR_OK || recv(f->fd, buf, got, 0) != got) { finish(f, 1); return; }
    tcp_output(f->tcp);
}

static void receive_udp(void *arg, struct udp_pcb *udp, struct pbuf *p,
                        const ip_addr_t *src, u16_t port) {
    struct binding *b = arg;
    if (b->kind == USB_UDP && ip_addr_cmp(src, &peer) && p->tot_len <= MTU) {
        uint8_t buf[MTU];
        int n = pbuf_copy_partial(p, buf, sizeof(buf), 0);
        if (!b->peer_port) b->peer_port = port;
        send(b->fd, buf, n, MSG_NOSIGNAL);
    }
    pbuf_free(p);
}

static void pump_udp(struct binding *b) {
    if (!b->peer_port || ip_addr_isany(&peer)) return;
    for (int i = 0; i < 8; i++) {
        uint8_t buf[MTU];
        int n = recv(b->fd, buf, sizeof(buf), 0);
        if (n <= 0) return;
        if (n > MTU - 48) continue;
        struct pbuf *p = pbuf_alloc(PBUF_TRANSPORT, n, PBUF_RAM);
        if (!p) return;
        pbuf_take(p, buf, n);
        udp_sendto(b->udp, p, &peer, b->peer_port);
        pbuf_free(p);
    }
}

static void release_binding(struct binding *b) {
    if (b->listener) tcp_close(b->listener);
    if (b->udp) udp_remove(b->udp);
    if (b->fd >= 0) close(b->fd);
    memset(b, 0, sizeof(*b));
}

void usbnet_unbind(int kind, int port) {
    // A media TEARDOWN may leave control and other streams running. Closing the
    // listener alone leaves its accepted flows alive and prevents reusing this port.
    if (kind == USB_TCP) {
        for (unsigned i = 0; i < COUNT(flows); i++) {
            struct flow *f = &flows[i];
            if (f->tcp && f->tcp->local_port == port) finish(f, 1);
        }
    }
    for (unsigned i = 0; i < COUNT(bindings); i++) {
        struct binding *b = &bindings[i];
        if (b->port && b->port == port && b->kind == kind) release_binding(b);
    }
}

int usbnet_bind(int kind, int port, int peer_port) {
    if (kind != USB_TCP && kind != USB_UDP && kind != USB_MIC) return 0;
    if (!running || port < 1 || port > 65535 || peer_port < 0 || peer_port > 65535) return 0;
    for (unsigned i = 0; i < COUNT(bindings); i++) {
        struct binding *b = &bindings[i];
        if (b->port) continue;
        *b = (struct binding){ .kind = kind, .port = port, .fd = -1, .peer_port = peer_port };
        if (kind == USB_TCP) {
            struct tcp_pcb *pcb = tcp_new_ip_type(IPADDR_TYPE_V6);
            if (!pcb) goto fail;
            if (tcp_bind(pcb, &local, port) == ERR_OK) b->listener = tcp_listen(pcb);
            if (!b->listener) { tcp_abort(pcb); goto fail; }
            tcp_arg(b->listener, b);
            tcp_accept(b->listener, accept_usb);
            return port;
        }
        b->udp = udp_new_ip_type(IPADDR_TYPE_V6);
        if (!b->udp || udp_bind(b->udp, &local, kind == USB_MIC ? 0 : port) != ERR_OK) goto fail;
        udp_recv(b->udp, receive_udp, b);
        b->fd = local_socket(SOCK_DGRAM);
        if (b->fd < 0) goto fail;
        struct sockaddr_in6 a = loopback(0);
        if (bind(b->fd, (struct sockaddr *)&a, sizeof(a))) goto fail;
        socklen_t len = sizeof(a);
        if (getsockname(b->fd, (struct sockaddr *)&a, &len)) goto fail;
        b->relay_port = ntohs(a.sin6_port);
        a = loopback(port);
        if (connect(b->fd, (struct sockaddr *)&a, sizeof(a))) goto fail;
        return b->relay_port;
fail:
        release_binding(b);
        return 0;
    }
    return 0;
}

void usbnet_poll(void) {
    if (!running) return;
    sys_check_timeouts();
    for (unsigned i = 0; i < COUNT(flows); i++) if (flows[i].tcp) pump_tcp(&flows[i]);
    for (unsigned i = 0; i < COUNT(bindings); i++) if (bindings[i].udp) pump_udp(&bindings[i]);
}

int usbnet_start(const uint8_t address[16]) {
    if (running) return 0;
    if (!initialized) { lwip_init(); initialized = 1; }
    else sys_restart_timeouts();
    memset(&nic, 0, sizeof(nic));
    memcpy(local.addr, address, 16);
    ip_addr_set_zero(&peer);
    if (!netif_add_noaddr(&nic, NULL, configure, ip6_input)) return 0;
    netif_ip6_addr_set(&nic, 0, &local);
    netif_ip6_addr_set_state(&nic, 0, IP6_ADDR_PREFERRED);
    netif_set_default(&nic);
    running = 1;
    netif_set_link_up(&nic);
    netif_set_up(&nic);
    // The USB Ethernet pump answers DNS-SD before unicast packets reach ip6_input.
    ip6_addr_t group;
    if (!ip6addr_aton("ff02::fb", &group) || mld6_joingroup_netif(&nic, &group) != ERR_OK) {
        usbnet_stop();
        return 0;
    }
    return 1;
}

void usbnet_stop(void) {
    if (!running) return;
    running = 0;
    for (unsigned i = 0; i < COUNT(flows); i++) if (flows[i].tcp) finish(&flows[i], 1);
    for (unsigned i = 0; i < COUNT(bindings); i++) if (bindings[i].port) release_binding(&bindings[i]);
    netif_remove(&nic);
    head = queued = 0;
}
