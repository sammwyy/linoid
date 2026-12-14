#define _GNU_SOURCE
#include <errno.h>
#include <netdb.h>
#include <nss.h>
#include <pwd.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/un.h>
#include <unistd.h>

// Registered only in the compatibility loader, never in the Android process.
__attribute__((constructor)) static void configure(void) {
    if (getenv("LINOID_DNS")) __nss_configure_lookup("hosts", "files linoid");
    if (getenv("LINOID_PROFILE")) __nss_configure_lookup("passwd", "linoid files");
}

// A session bus authenticates the real socket UID and needs its passwd record.
// Resolve only the active profile, without modifying Fedora's system accounts.
enum nss_status _nss_linoid_getpwuid_r(uid_t uid, struct passwd *pwd, char *buf, size_t size, int *err) {
    const char *name = getenv("LINOID_PROFILE"), *home = getenv("HOME");
    if (!uid || uid != getuid() || !name || !*name || !home || !strcmp(name, "root"))
        return NSS_STATUS_NOTFOUND;
    size_t length = strlen(name) + 1;
    if (length + strlen(home) + 1 > size) {
        *err = ERANGE;
        return NSS_STATUS_TRYAGAIN;
    }
    memcpy(buf, name, length);
    strcpy(buf + length, home);
    *pwd = (struct passwd){.pw_name = buf, .pw_passwd = "!", .pw_uid = uid, .pw_gid = getgid(),
                           .pw_gecos = buf, .pw_dir = buf + length, .pw_shell = "/bin/bash"};
    return NSS_STATUS_SUCCESS;
}

enum nss_status _nss_linoid_getpwnam_r(const char *name, struct passwd *pwd, char *buf, size_t size, int *err) {
    const char *profile = getenv("LINOID_PROFILE");
    if (!profile || strcmp(name, profile)) return NSS_STATUS_NOTFOUND;
    return _nss_linoid_getpwuid_r(getuid(), pwd, buf, size, err);
}

struct answer {
    struct gaih_addrtuple tuples[16];
    char *addresses[17];
    char name[254];
};

static int query(int fd, const char *endpoint, const char *name, int family, struct answer *out) {
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    size_t n = strlen(endpoint);
    if (!n || n >= sizeof(addr.sun_path)) return -1;
    memcpy(addr.sun_path + 1, endpoint, n);
    struct timeval timeout = {.tv_sec = 10};
    if (setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) ||
        connect(fd, (struct sockaddr *)&addr, offsetof(struct sockaddr_un, sun_path) + 1 + n)) return -1;
    unsigned char request[254], count;
    n = strlen(name);
    if (!n || n > 253) return 0;
    request[0] = n;
    memcpy(request + 1, name, n);
    if (send(fd, request, n + 1, MSG_NOSIGNAL) != (ssize_t)n + 1 ||
        recv(fd, &count, 1, MSG_WAITALL) != 1 || count > 16) return -1;
    memcpy(out->name, name, n + 1);
    int used = 0;
    for (unsigned i = 0; i < count; ++i) {
        unsigned char length;
        uint32_t ip[4] = {0};
        if (recv(fd, &length, 1, MSG_WAITALL) != 1 || (length != 4 && length != 16) ||
            recv(fd, ip, length, MSG_WAITALL) != length) return -1;
        int type = length == 4 ? AF_INET : AF_INET6;
        if (family != AF_UNSPEC && family != type) continue;
        struct gaih_addrtuple *tuple = &out->tuples[used];
        tuple->name = out->name;
        tuple->family = type;
        memcpy(tuple->addr, ip, sizeof(ip));
        if (used) out->tuples[used - 1].next = tuple;
        out->addresses[used++] = (char *)tuple->addr;
    }
    return used;
}

static enum nss_status lookup(const char *name, int family, char *buf, size_t size, int *err,
                              int *herr, struct answer **result) {
    size_t padding = -(uintptr_t)buf % _Alignof(struct answer);
    if (size < sizeof(struct answer) + padding) {
        *err = ERANGE;
        *herr = NETDB_INTERNAL;
        return NSS_STATUS_TRYAGAIN;
    }
    *result = memset(buf + padding, 0, sizeof(struct answer));
    const char *endpoint = getenv("LINOID_DNS");
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    int count = fd >= 0 && endpoint ? query(fd, endpoint, name, family, *result) : -1;
    if (fd >= 0) close(fd);
    if (count > 0) return NSS_STATUS_SUCCESS;
    *err = count ? EAGAIN : ENOENT;
    *herr = count ? TRY_AGAIN : HOST_NOT_FOUND;
    return count ? NSS_STATUS_TRYAGAIN : NSS_STATUS_NOTFOUND;
}

enum nss_status _nss_linoid_gethostbyname4_r(const char *name, struct gaih_addrtuple **tuple,
        char *buf, size_t size, int *err, int *herr, int32_t *ttl) {
    struct answer *out;
    enum nss_status status = lookup(name, AF_UNSPEC, buf, size, err, herr, &out);
    if (status == NSS_STATUS_SUCCESS) {
        if (*tuple) **tuple = out->tuples[0];
        else *tuple = out->tuples;
        if (ttl) *ttl = 0;
    }
    return status;
}

enum nss_status _nss_linoid_gethostbyname2_r(const char *name, int family, struct hostent *entry,
        char *buf, size_t size, int *err, int *herr) {
    struct answer *out;
    enum nss_status status = lookup(name, family, buf, size, err, herr, &out);
    if (status == NSS_STATUS_SUCCESS) {
        entry->h_name = out->name;
        entry->h_aliases = &out->addresses[16];
        entry->h_addrtype = family;
        entry->h_length = family == AF_INET ? 4 : 16;
        entry->h_addr_list = out->addresses;
    }
    return status;
}

enum nss_status _nss_linoid_gethostbyname_r(const char *name, struct hostent *entry,
        char *buf, size_t size, int *err, int *herr) {
    return _nss_linoid_gethostbyname2_r(name, AF_INET, entry, buf, size, err, herr);
}
