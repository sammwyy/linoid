#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

extern int __openat_2(int, const char *, int);

// RPM 6 starts each payload directory walk with openat(-1, "/", ...).
// Anchor that descriptor in Fedora, without changing RPM's file names.
int __openat64_2(int dirfd, const char *path, int flags) {
    if (!strcmp(path, "/")) {
        const char *root = getenv("LINOID_PHYSICAL_ROOT");
        if (!root || root[0] != '/' || !root[1]) { errno = EINVAL; return -1; }
        path = root;
    }
    int fd = __openat_2(dirfd, path, flags);
    // Do not let RPM retry a symlink without O_NOFOLLOW on a shared UID.
    if (fd < 0 && errno == ELOOP && (flags & O_NOFOLLOW)) errno = ENOTDIR;
    return fd;
}

int symlinkat(const char *target, int dirfd, const char *name) {
    __typeof__(&symlinkat) create = dlsym(RTLD_NEXT, "symlinkat");
    if (*target != '/') return create(target, dirfd, name);
    // Keep guest-absolute links usable even if the image is later moved
    // or opened from the isolated backend.
    const char *root = getenv("LINOID_PHYSICAL_ROOT");
    char proc[64], dir[PATH_MAX], path[PATH_MAX];
    snprintf(proc, sizeof(proc), "/proc/self/fd/%d", dirfd);
    ssize_t n = readlink(proc, dir, sizeof(dir));
    if (n < 0) return -1;
    if (!root || (size_t)n >= sizeof(dir) || (size_t)n <= strlen(root)
            || memcmp(dir, root, strlen(root)) || dir[strlen(root)] != '/') {
        errno = EINVAL;
        return -1;
    }
    size_t used = 0, len = strlen(target);
    for (size_t i = strlen(root); i < (size_t)n; ++i) {
        if (dir[i] != '/') continue;
        if (used + 3 + len > sizeof(path)) { errno = ENAMETOOLONG; return -1; }
        memcpy(path + used, "../", 3);
        used += 3;
    }
    memcpy(path + used, target + 1, len);
    return create(path, dirfd, name);
}

// The real owner is always the app UID. Do not materialize set-id bits.
int fchmod(int fd, mode_t mode) {
    __typeof__(&fchmod) set = dlsym(RTLD_NEXT, "fchmod");
    return set(fd, mode & ~(S_ISUID | S_ISGID));
}

int fchmodat(int fd, const char *path, mode_t mode, int flags) {
    __typeof__(&fchmodat) set = dlsym(RTLD_NEXT, "fchmodat");
    return set(fd, path, mode & ~(S_ISUID | S_ISGID), flags);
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
