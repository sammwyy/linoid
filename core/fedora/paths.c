#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

extern FILE *htop_stat(void);
extern int htop_metric(const char *path);

// Compatibility only: the kernel still sees Android paths. Keep device,
// procfs, sysfs and Android's app/library paths in the host view.
static int under(const char *path, const char *base) {
    if (!base || *base != '/') return 0;
    size_t len = strlen(base);
    return !strncmp(path, base, len) && (!path[len] || path[len] == '/');
}

__attribute__((visibility("hidden"))) const char *translate(const char *path, char *buffer) {
    if (!path || *path != '/') return path;
    while (path[1] == '/') ++path;
    const char *root = getenv("LINOID_ROOT");
    if (!root || *root != '/' || under(path, root) || under(path, getenv("LINOID_PHYSICAL_ROOT"))
        || under(path, getenv("PAYLOAD")) || under(path, getenv("LIBS"))
        || under(path, getenv("CONSOLE_RC"))) return path;
    if (path[1]) {
        static const char *const dirs[] = {
            "/bin", "/boot", "/etc", "/home", "/lib", "/lib64", "/media", "/mnt",
            "/opt", "/root", "/run", "/sbin", "/srv", "/tmp", "/usr", "/var", NULL
        };
        int i = 0;
        while (dirs[i] && !under(path, dirs[i])) ++i;
        if (!dirs[i]) return path;
    }
    size_t len = strlen(root);
    if (len + strlen(path) >= PATH_MAX) {
        errno = ENAMETOOLONG;
        return NULL;
    }
    memcpy(buffer, root, len);
    char *end = buffer + len;
    while (*path) {
        while (*path == '/') ++path;
        size_t n = strcspn(path, "/");
        if (n == 2 && path[0] == '.' && path[1] == '.') {
            if (end == buffer + len) {
                errno = EACCES;
                return NULL;
            }
            while (*--end != '/') {}
        } else if (n && !(n == 1 && *path == '.')) {
            *end++ = '/';
            memcpy(end, path, n);
            end += n;
        }
        path += n;
    }
    if (end > buffer + len && path[-1] == '/') *end++ = '/';
    *end = 0;
    return buffer;
}

// Resolve the next implementation, not a raw syscall. The loader uses the
// same glibc ABI for the wrapper and the caller, including large-file aliases.
#define NEXT(fn) ((__typeof__(&fn))dlsym(RTLD_NEXT, #fn))
#define WRAP(result, fn, args, call, failure) \
    result fn args { \
        char buffer[PATH_MAX]; \
        const char *p = translate(path, buffer); \
        if (!p) return failure; \
        return NEXT(fn) call; \
    }

// htop 3.4 reads stat via stdio, but uses open/read for uptime and load.
// Other programs must still see the actual procfs access errors.
static int htop_denied(void) {
    return (errno == EACCES || errno == EPERM) && program_invocation_short_name
        && !strcmp(program_invocation_short_name, "htop");
}

#define OPEN(fn, args, call) \
    int fn args { \
        mode_t mode = 0; \
        if ((flags & O_CREAT) || (flags & O_TMPFILE) == O_TMPFILE) { \
            va_list ap; \
            va_start(ap, flags); \
            mode = va_arg(ap, mode_t); \
            va_end(ap); \
        } \
        char buffer[PATH_MAX]; \
        const char *p = translate(path, buffer); \
        if (!p) return -1; \
        int result = NEXT(fn) call; \
        if (result < 0 && flags == O_RDONLY && htop_denied()) return htop_metric(p); \
        return result; \
    }

OPEN(open, (const char *path, int flags, ...), (p, flags, mode))
OPEN(open64, (const char *path, int flags, ...), (p, flags, mode))
OPEN(openat, (int fd, const char *path, int flags, ...), (fd, p, flags, mode))
OPEN(openat64, (int fd, const char *path, int flags, ...), (fd, p, flags, mode))
FILE *fopen(const char *path, const char *mode) {
    char buffer[PATH_MAX];
    const char *p = translate(path, buffer);
    if (!p) return NULL;
    FILE *file = NEXT(fopen)(p, mode);
    if (!file && htop_denied() && !strcmp(p, "/proc/stat") && !strcmp(mode, "r")) return htop_stat();
    return file;
}
WRAP(FILE *, fopen64, (const char *path, const char *mode), (p, mode), NULL)
WRAP(DIR *, opendir, (const char *path), (p), NULL)
WRAP(int, stat, (const char *path, struct stat *s), (p, s), -1)
WRAP(int, stat64, (const char *path, struct stat64 *s), (p, s), -1)
WRAP(int, lstat, (const char *path, struct stat *s), (p, s), -1)
WRAP(int, lstat64, (const char *path, struct stat64 *s), (p, s), -1)
WRAP(int, fstatat, (int fd, const char *path, struct stat *s, int f), (fd, p, s, f), -1)
WRAP(int, fstatat64, (int fd, const char *path, struct stat64 *s, int f), (fd, p, s, f), -1)
WRAP(int, statx, (int fd, const char *path, int f, unsigned mask, struct statx *s), (fd, p, f, mask, s), -1)
WRAP(int, access, (const char *path, int mode), (p, mode), -1)
WRAP(int, faccessat, (int fd, const char *path, int mode, int f), (fd, p, mode, f), -1)
WRAP(int, chdir, (const char *path), (p), -1)
WRAP(int, mkdir, (const char *path, mode_t mode), (p, mode), -1)
WRAP(int, mkdirat, (int fd, const char *path, mode_t mode), (fd, p, mode), -1)
WRAP(int, rmdir, (const char *path), (p), -1)
WRAP(int, unlink, (const char *path), (p), -1)
WRAP(int, unlinkat, (int fd, const char *path, int f), (fd, p, f), -1)
WRAP(ssize_t, readlink, (const char *path, char *s, size_t n), (p, s, n), -1)
WRAP(ssize_t, readlinkat, (int fd, const char *path, char *s, size_t n), (fd, p, s, n), -1)

int rename(const char *from, const char *to) {
    char a[PATH_MAX], b[PATH_MAX];
    const char *src = translate(from, a), *dest = translate(to, b);
    return src && dest ? NEXT(rename)(src, dest) : -1;
}
