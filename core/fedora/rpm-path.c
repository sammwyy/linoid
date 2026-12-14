#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>

extern int __openat_2(int, const char *, int);

// RPM 6 ensureDir walks every ancestor with the fortified, no-mode openat64.
// App storage has search-only parents. O_PATH permits traversal, not listing
// or modifying their contents. Never change the semantics for regular files.
int __openat64_2(int dirfd, const char *path, int flags) {
    int fd = __openat_2(dirfd, path, flags);
    if (fd < 0 && errno == EACCES && flags == (O_RDONLY | O_NOFOLLOW)) {
        fd = openat(dirfd, path, O_PATH | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
        if (fd < 0) errno = EACCES;
    }
    return fd;
}
