#define _GNU_SOURCE
#include <dirent.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

// Android can expose residency counters without exposing /proc/stat.
// The sum measures idle time, not the user/kernel split of the busy time.
static long long idle_ticks(int cpu, long hz) {
    long long micros = 0;
    for (int state = 0; state < 64; state++) {
        char path[128];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpuidle/state%d/time", cpu, state);
        FILE *file = fopen(path, "r");
        if (!file) return state ? micros * hz / 1000000 : -1;
        long long value;
        int ok = fscanf(file, "%lld", &value);
        fclose(file);
        if (ok != 1 || value < 0) return -1;
        micros += value;
    }
    return micros * hz / 1000000;
}

static int running(void) {
    DIR *dir = opendir("/proc");
    if (!dir) return 0;
    int count = 0;
    uid_t uid = getuid();
    struct dirent *entry;
    while ((entry = readdir(dir))) {
        if (entry->d_name[0] < '0' || entry->d_name[0] > '9') continue;
        struct stat info;
        if (fstatat(dirfd(dir), entry->d_name, &info, AT_SYMLINK_NOFOLLOW) || info.st_uid != uid) continue;
        char path[64], line[512];
        if (snprintf(path, sizeof(path), "/proc/%s/stat", entry->d_name) >= (int)sizeof(path)) continue;
        FILE *file = fopen(path, "r");
        if (!file) continue;
        if (fgets(line, sizeof(line), file)) {
            const char *end = strrchr(line, ')');
            if (end && !strncmp(end, ") R ", 4)) count++;
        }
        fclose(file);
    }
    closedir(dir);
    return count;
}

__attribute__((visibility("hidden"))) FILE *htop_stat(void) {
    struct timespec boot, now, elapsed;
    long hz = sysconf(_SC_CLK_TCK);
    long cpus = sysconf(_SC_NPROCESSORS_ONLN);
    if (hz <= 0 || cpus <= 0 || cpus > 256 || clock_gettime(CLOCK_BOOTTIME, &boot)
            || clock_gettime(CLOCK_REALTIME, &now) || clock_gettime(CLOCK_MONOTONIC, &elapsed)) return NULL;
    long long ticks = elapsed.tv_sec * hz + elapsed.tv_nsec * hz / 1000000000;
    long long idle[256], total = 0;
    for (int i = 0; i < cpus; ++i) {
        idle[i] = idle_ticks(i, hz);
        if (idle[i] >= 0 && idle[i] <= ticks) total += idle[i];
        else {
            // Leave unavailable cores out of the meters, not pegged at 100%.
            idle[i] = -1;
            total += ticks;
        }
    }
    FILE *stat = fmemopen(NULL, 128 * (cpus + 2), "w+");
    if (!stat) return NULL;
    // htop uses the aggregate tick delta as the process CPU% denominator.
    fprintf(stat, "cpu  %lld 0 0 %lld\n", ticks * cpus - total, total);
    for (int i = 0; i < cpus; ++i) {
        if (idle[i] >= 0) fprintf(stat, "cpu%d %lld 0 0 %lld\n", i, ticks - idle[i], idle[i]);
    }
    fprintf(stat, "btime %lld\nprocs_running %d\n",
            (long long)(now.tv_sec - boot.tv_sec - (now.tv_nsec < boot.tv_nsec)), running());
    rewind(stat);
    return stat;
}

__attribute__((visibility("hidden"))) int htop_metric(const char *path) {
    char text[128];
    int size;
    if (!strcmp(path, "/proc/uptime")) {
        struct timespec boot;
        if (clock_gettime(CLOCK_BOOTTIME, &boot)) return -1;
        // htop requires a second field but only consumes uptime.
        size = snprintf(text, sizeof(text), "%lld.%02ld nan\n", (long long)boot.tv_sec, boot.tv_nsec / 10000000);
    } else if (!strcmp(path, "/proc/loadavg")) {
        double load[3];
        if (getloadavg(load, 3) != 3) return -1;
        size = snprintf(text, sizeof(text), "%.2f %.2f %.2f\n", load[0], load[1], load[2]);
    } else return -1;

    int fd[2];
    if (size <= 0 || size >= (int)sizeof(text) || pipe2(fd, O_CLOEXEC)) return -1;
    ssize_t written = write(fd[1], text, size);
    close(fd[1]);
    if (written == size) return fd[0];
    close(fd[0]);
    return -1;
}
