#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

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

// RPM 6 creates a whole group of temporary links before unpacking the
// payload into the first inode. Copy only after RPM has verified and
// chmod'ed that file, when it sets the group's final timestamps.
static _Thread_local struct {
    dev_t device;
    ino_t inode;
    int fd[256];
    size_t count;
} copies;

static int temporary(const char *name) {
    const char *suffix = strrchr(name, ';');
    return !strchr(name, '/') && suffix && strlen(suffix + 1) == 8 &&
           strspn(suffix + 1, "0123456789abcdef") == 8;
}

int linkat(int from, const char *source, int to, const char *dest, int flags) {
    __typeof__(&linkat) link_file = dlsym(RTLD_NEXT, "linkat");
    if (!link_file(from, source, to, dest, flags)) return 0;
    if (flags || (errno != EPERM && errno != EACCES && errno != ENOENT && errno != EXDEV)
            || !temporary(source) || !temporary(dest)) return -1;
    struct stat st;
    if (fstatat(from, source, &st, AT_SYMLINK_NOFOLLOW) || !S_ISREG(st.st_mode)
            || st.st_uid != getuid() || (st.st_mode & 0777) != 0200) return -1;
    if ((copies.count && (copies.device != st.st_dev || copies.inode != st.st_ino))
            || copies.count == sizeof(copies.fd) / sizeof(copies.fd[0])) {
        errno = EMLINK;
        return -1;
    }
    int fd = openat(to, dest, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0200);
    if (fd < 0) return -1;
    copies.device = st.st_dev;
    copies.inode = st.st_ino;
    copies.fd[copies.count++] = fd;
    return 0;
}

static int copy_data(int source, int dest) {
    char buffer[32768];
    off_t offset = 0;
    for (;;) {
        ssize_t size = pread(source, buffer, sizeof(buffer), offset);
        if (size < 0 && errno == EINTR) continue;
        if (size <= 0) return (int)size;
        for (ssize_t done = 0; done < size;) {
            ssize_t n = write(dest, buffer + done, size - done);
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) return -1;
            done += n;
        }
        offset += size;
    }
}

int futimens(int fd, const struct timespec times[2]) {
    __typeof__(&futimens) set_times = dlsym(RTLD_NEXT, "futimens");
    if (!copies.count) return set_times(fd, times);
    struct stat st;
    if (fstat(fd, &st)) return -1;
    if (st.st_dev != copies.device || st.st_ino != copies.inode) return set_times(fd, times);
    char path[64];
    snprintf(path, sizeof(path), "/proc/self/fd/%d", fd);
    int source = open(path, O_RDONLY | O_CLOEXEC);
    int error = source < 0 ? errno : 0;
    while (copies.count) {
        int target = copies.fd[--copies.count];
        if (!error && (copy_data(source, target) || fchmod(target, st.st_mode & 0777)
                       || set_times(target, times))) error = errno ? errno : EIO;
        if (close(target) && !error) error = errno;
    }
    if (source >= 0) close(source);
    if (error) {
        errno = error;
        return -1;
    }
    return set_times(fd, times);
}
