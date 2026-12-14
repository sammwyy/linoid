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
#include <sys/auxv.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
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

// PulseAudio drops saved IDs even as an ordinary user. Only accept a
// no-op verified against all three kernel IDs; never change credentials.
int setresgid(gid_t r, gid_t e, gid_t s) {
    gid_t real, effective, saved;
    if (getresgid(&real, &effective, &saved)) return -1;
    if ((r == (gid_t)-1 || r == real) && (e == (gid_t)-1 || e == effective)
            && (s == (gid_t)-1 || s == saved)) return 0;
    errno = EPERM;
    return -1;
}

int setresuid(uid_t r, uid_t e, uid_t s) {
    uid_t real, effective, saved;
    if (getresuid(&real, &effective, &saved)) return -1;
    if ((r == (uid_t)-1 || r == real) && (e == (uid_t)-1 || e == effective)
            && (s == (uid_t)-1 || s == saved)) return 0;
    errno = EPERM;
    return -1;
}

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
// Fedora builds with _FORTIFY_SOURCE. These entry points bypass open()
// but must keep glibc's checks for a required mode argument.
extern int __open_2(const char *, int);
extern int __open64_2(const char *, int);
extern int __openat_2(int, const char *, int);
extern int __openat64_2(int, const char *, int);
WRAP(int, __open_2, (const char *path, int flags), (p, flags), -1)
WRAP(int, __open64_2, (const char *path, int flags), (p, flags), -1)
WRAP(int, __openat_2, (int fd, const char *path, int flags), (fd, p, flags), -1)
WRAP(int, __openat64_2, (int fd, const char *path, int flags), (fd, p, flags), -1)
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
void *dlopen(const char *path, int flags) {
    char buffer[PATH_MAX];
    if (!path || *path != '/') return NEXT(dlopen)(path, flags);
    const char *p = translate(path, buffer);
    return p ? NEXT(dlopen)(p, flags) : NULL;
}
WRAP(int, stat, (const char *path, struct stat *s), (p, s), -1)
WRAP(int, stat64, (const char *path, struct stat64 *s), (p, s), -1)
WRAP(int, lstat, (const char *path, struct stat *s), (p, s), -1)
WRAP(int, lstat64, (const char *path, struct stat64 *s), (p, s), -1)
WRAP(int, fstatat, (int fd, const char *path, struct stat *s, int f), (fd, p, s, f), -1)
WRAP(int, fstatat64, (int fd, const char *path, struct stat64 *s, int f), (fd, p, s, f), -1)
WRAP(int, statx, (int fd, const char *path, int f, unsigned mask, struct statx *s), (fd, p, f, mask, s), -1)
WRAP(int, statvfs, (const char *path, struct statvfs *s), (p, s), -1)
WRAP(int, statvfs64, (const char *path, struct statvfs64 *s), (p, s), -1)
WRAP(int, access, (const char *path, int mode), (p, mode), -1)
WRAP(int, faccessat, (int fd, const char *path, int mode, int f), (fd, p, mode, f), -1)
WRAP(int, chdir, (const char *path), (p), -1)
WRAP(int, mkdir, (const char *path, mode_t mode), (p, mode), -1)
WRAP(int, mkdirat, (int fd, const char *path, mode_t mode), (fd, p, mode), -1)
WRAP(int, rmdir, (const char *path), (p), -1)
WRAP(int, unlink, (const char *path), (p), -1)
WRAP(int, unlinkat, (int fd, const char *path, int f), (fd, p, f), -1)
// When ld.so is invoked explicitly, procfs names the loader. glibc's
// AT_EXECFN names the ELF it actually loaded. Programs use this directory
// to locate their own shared objects, resource files and child executables.
static const char *executable(const char *path) {
    if (strcmp(path, "/proc/self/exe") && strcmp(path, "/proc/thread-self/exe")) return NULL;
    const char *file = (const char *)getauxval(AT_EXECFN);
    if (file && (under(file, getenv("LINOID_ROOT")) || under(file, getenv("LINOID_PHYSICAL_ROOT"))))
        return file;
    return NULL;
}

ssize_t readlinkat(int fd, const char *path, char *s, size_t n) {
    char buffer[PATH_MAX];
    const char *file = executable(path);
    if (file && n && NEXT(realpath)(file, buffer)) {
        size_t len = strnlen(buffer, n);
        memcpy(s, buffer, len);
        return (ssize_t)len;
    }
    const char *p = translate(path, buffer);
    return p ? NEXT(readlinkat)(fd, p, s, n) : -1;
}

ssize_t readlink(const char *path, char *s, size_t n) {
    return readlinkat(AT_FDCWD, path, s, n);
}

char *realpath(const char *path, char *out) {
    char buffer[PATH_MAX];
    const char *file = path ? executable(path) : NULL;
    const char *p = file ? file : translate(path, buffer);
    return p ? NEXT(realpath)(p, out) : NULL;
}

extern char *__realpath_chk(const char *, char *, size_t);
char *__realpath_chk(const char *path, char *out, size_t n) {
    char buffer[PATH_MAX];
    const char *file = path ? executable(path) : NULL;
    const char *p = file ? file : translate(path, buffer);
    return p ? NEXT(__realpath_chk)(p, out, n) : NULL;
}

int rename(const char *from, const char *to) {
    char a[PATH_MAX], b[PATH_MAX];
    const char *src = translate(from, a), *dest = translate(to, b);
    return src && dest ? NEXT(rename)(src, dest) : -1;
}
