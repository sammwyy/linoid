#include "manager.h"

#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <unistd.h>

static JournalFile *journal;
static MMapCache *cache;
static bool unavailable;
static int lock_fd = -1;

void close_journal() {
    if (journal) journal = journal_file_offline_close(journal);
    if (cache) cache = mmap_cache_unref(cache);
    if (lock_fd >= 0) close(lock_fd);
    lock_fd = -1;
}

static int open_journal() {
    string dir = getenv("LINOID_JOURNAL");
    string path = dir + "/user.journal";
    if (lock_fd < 0) {
        lock_fd = open(dir.c_str(), O_DIRECTORY | O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
        if (lock_fd < 0 || flock(lock_fd, LOCK_EX | LOCK_NB)) return -errno;
    }
    struct stat st{};
    // Retain one generation. Never follow a link supplied by a guest.
    if (!lstat(path.c_str(), &st)) {
        if (!S_ISREG(st.st_mode) || st.st_nlink != 1) return -EINVAL;
        if (st.st_size >= 16 * 1024 * 1024) {
            if (journal) journal = journal_file_offline_close(journal);
            if (rename(path.c_str(), (dir + "/previous.journal").c_str())) return -errno;
        }
    }
    if (journal) return 0;
    if (!cache) cache = mmap_cache_new();
    if (!cache) return -ENOMEM;
    auto open_file = [&] {
        return journal_file_open(-EBADF, path.c_str(), O_CREAT | O_RDWR | O_NOFOLLOW, 0, 0600,
                                 UINT64_MAX, nullptr, cache, nullptr, &journal);
    };
    int result = open_file();
    // Android can kill the app before the journal's ONLINE flag is cleared.
    // The profile lock distinguishes this case from another live writer.
    if (result != -EBUSY && result != -ESHUTDOWN) return result;
    if (rename(path.c_str(), (dir + "/previous.journal").c_str())) return -errno;
    return open_file();
}

void Service::log(const string &message, int priority) const {
    if (unavailable) return;
    string fields[] = {"MESSAGE=" + message, "PRIORITY=" + std::to_string(priority),
        "_SYSTEMD_USER_UNIT=" + unit.name, "_SYSTEMD_UNIT=" + unit.name, "SYSLOG_IDENTIFIER=" + unit.name,
        "_UID=" + std::to_string(getuid()), "_PID=" + std::to_string(pid ? pid : getpid())};
    iovec entries[std::size(fields)];
    for (size_t i = 0; i < std::size(fields); ++i) entries[i] = {fields[i].data(), fields[i].size()};
    int r = open_journal();
    if (r >= 0) r = journal_file_append_entry(journal, nullptr, nullptr, entries, std::size(entries),
                                               nullptr, nullptr, nullptr, nullptr);
    if (r < 0) {
        fprintf(stderr, "Journal unavailable: %s\n", strerror(-r));
        unavailable = true;
    }
}
