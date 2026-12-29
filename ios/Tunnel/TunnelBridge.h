// Kernel control definitions that the iOS SDK leaves out of its public headers.
// They find the utun descriptor that NetworkExtension opened for this provider.
#ifndef TunnelBridge_h
#define TunnelBridge_h

#include <stdint.h>
#include <sys/ioctl.h>
#include <sys/socket.h>

#define WAEVUE_CTLIOCGINFO 0xc0644e03UL
#define WAEVUE_AF_SYSTEM 32

struct waevue_ctl_info {
    uint32_t ctl_id;
    char ctl_name[96];
};

struct waevue_sockaddr_ctl {
    unsigned char sc_len;
    unsigned char sc_family;
    uint16_t ss_sysaddr;
    uint32_t sc_id;
    uint32_t sc_unit;
    uint32_t sc_reserved[5];
};

/// The descriptor of the provider's utun interface, or -1.
static inline int waevue_tunnel_fd(void) {
    struct waevue_ctl_info info = {0};
    const char *name = "com.apple.net.utun_control";
    for (int i = 0; name[i] && i < 95; i++) info.ctl_name[i] = name[i];
    for (int fd = 0; fd <= 1024; fd++) {
        struct waevue_sockaddr_ctl addr = {0};
        socklen_t len = sizeof(addr);
        if (getpeername(fd, (struct sockaddr *)&addr, &len) != 0 || addr.sc_family != WAEVUE_AF_SYSTEM) continue;
        if (info.ctl_id == 0 && ioctl(fd, WAEVUE_CTLIOCGINFO, &info) != 0) continue;
        if (addr.sc_id == info.ctl_id) return fd;
    }
    return -1;
}

#endif
