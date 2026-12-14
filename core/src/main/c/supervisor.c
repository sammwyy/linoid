#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/capability.h>
#include <linux/securebits.h>
#include <poll.h>
#include <sched.h>
#include <signal.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mount.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static bool isolated;
static pid_t shell;
static pid_t manager;
static pid_t bus;
static pid_t audio;
static int master;
static int graphics = -1;

static void fail(const char *step) {
    perror(step);
    _exit(125);
}

static void map(const char *file, const char *value) {
    int fd = open(file, O_WRONLY | O_CLOEXEC);
    if (fd < 0 || write(fd, value, strlen(value)) != (ssize_t)strlen(value)) fail(file);
    close(fd);
}

static void namespaces(void) {
    char uid[64], gid[64];
    snprintf(uid, sizeof(uid), "0 %u 1\n", getuid());
    snprintf(gid, sizeof(gid), "0 %u 1\n", getgid());
    if (unshare(CLONE_NEWUSER)) fail("unshare user");
    map("/proc/self/setgroups", "deny");
    map("/proc/self/uid_map", uid);
    map("/proc/self/gid_map", gid);
    if (unshare(CLONE_NEWNS | CLONE_NEWPID | CLONE_NEWIPC | CLONE_NEWUTS | CLONE_NEWNET))
        fail("unshare mount/pid/ipc/uts/net");
    if (mount(NULL, "/", NULL, MS_REC | MS_PRIVATE, NULL)) fail("private mounts");
}

static void enter_root(void) {
    char root[4096];
    if (!getcwd(root, sizeof(root))) fail("root path");
    if (mount(".", ".", NULL, MS_BIND, NULL)) fail("bind root");
    if (chdir(root)) fail("enter bind mount");
    struct stat st;
    if (lstat("dev", &st) || !S_ISDIR(st.st_mode)) fail("invalid dev directory");
    if (mount("tmpfs", "dev", "tmpfs", MS_NOSUID | MS_NOEXEC, "size=1m")) fail("mount dev");
    if (mkdir("dev/pts", 0755) ||
        mount("devpts", "dev/pts", "devpts", MS_NOSUID | MS_NOEXEC, "newinstance,ptmxmode=0666,mode=620") ||
        symlink("pts/ptmx", "dev/ptmx")) fail("mount devpts");
    const char *devices[] = {"dev/null", "dev/zero", "dev/urandom", "dev/tty"};
    for (unsigned i = 0; i < sizeof(devices) / sizeof(*devices); ++i) {
        char path[32];
        snprintf(path, sizeof(path), "/%s", devices[i]);
        int fd = creat(devices[i], 0600);
        if (fd < 0 || mount(path, devices[i], NULL, MS_BIND, NULL)) fail(path);
        close(fd);
    }
    // An unprivileged proc mount needs the original procfs still visible.
    if (lstat("proc", &st) || !S_ISDIR(st.st_mode)) fail("invalid proc directory");
    if (mount("proc", "proc", "proc", MS_RDONLY | MS_NOSUID | MS_NOEXEC | MS_NODEV, NULL))
        fail("mount proc");
    if (syscall(SYS_pivot_root, ".", ".") || umount2(".", MNT_DETACH) || chdir("/"))
        fail("pivot_root");
    if (sethostname("linoid", 6)) fail("hostname");
    if (prctl(PR_SET_SECUREBITS, SECBIT_NOROOT | SECBIT_NOROOT_LOCKED)) fail("securebits");
    struct __user_cap_header_struct header = {_LINUX_CAPABILITY_VERSION_3, 0};
    struct __user_cap_data_struct empty[2] = {0};
    if (syscall(SYS_capset, &header, empty)) fail("drop capabilities");
}

static void parent_death(pid_t parent) {
    if (prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != parent) _exit(125);
}

static void launch(int input, const char *program) {
    if (dup2(input, STDIN_FILENO) < 0 || (!program && dup2(input, STDOUT_FILENO) < 0)
            || dup2(STDOUT_FILENO, STDERR_FILENO) < 0)
        fail("redirect");
    signal(SIGPIPE, SIG_DFL);
    if (program) {
        execl(program, program, (char *)NULL);
        fail(program);
    }
    if (isolated) {
        const char *home = getenv("HOME");
        if (!home || chdir(home)) fail("home");
        execl("/bin/bash", "bash", "--noprofile", "--norc", "-i", (char *)NULL);
    } else {
        char bash[4096];
        const char *loader = getenv("LOADER");
        if (!loader || !getenv("PAYLOAD") || !getenv("LIBS") || !getenv("CONSOLE_RC")) _exit(126);
        snprintf(bash, sizeof(bash), "%s/libbash.so", getenv("PAYLOAD"));
        const char *paths = getenv("LINOID_PATHS");
        if (paths) {
            execl(loader, loader, "--library-path", getenv("LIBS"), "--preload", paths,
                  "--argv0", "bash", bash, "--noprofile", "--rcfile", getenv("CONSOLE_RC"), "-i", (char *)NULL);
            fail("exec console");
        }
        execl(loader, loader, "--library-path", getenv("LIBS"), "--argv0", "bash",
              bash, "--noprofile", "--rcfile", getenv("CONSOLE_RC"), "-i", (char *)NULL);
    }
    fail("exec Fedora Bash");
}

static bool owned(pid_t pid) {
    if (pid <= 1 || pid == getpid() || pid == manager || pid == bus || pid == audio) return false;
    pid_t sid = getsid(pid);
    if (graphics >= 0) return sid == getpid();
    return isolated || sid == shell || (manager > 0 && sid == manager);
}

static void start_bus(void) {
    const char *binary = getenv("LINOID_DBUS");
    if (isolated || !binary) return;
    int ready[2];
    if (pipe2(ready, O_CLOEXEC)) return;
    pid_t parent = getpid();
    bus = fork();
    if (bus) {
        close(ready[1]);
        struct pollfd wait = {ready[0], POLLIN, 0};
        char address[256] = {0};
        if (poll(&wait, 1, 2000) > 0 && read(ready[0], address, sizeof(address) - 1) > 0 &&
                !strncmp(address, "unix:path=", 10)) fprintf(stderr, "BUS Running\n");
        else fprintf(stderr, "BUS Unavailable\n");
        close(ready[0]);
        return;
    }
    parent_death(parent);
    close(ready[0]);
    int fd = open("/dev/null", O_RDWR | O_CLOEXEC);
    if (setsid() < 0 || fd < 0 || dup2(fd, 0) < 0 || dup2(ready[1], 1) < 0 || dup2(fd, 2) < 0) _exit(125);
    execl(getenv("LOADER"), "ld.so", "--library-path", getenv("LINOID_LIBRARIES"), "--preload",
          getenv("LINOID_PRELOAD"), "--argv0", "dbus-daemon", binary, "--nofork", "--nopidfile",
          "--print-address=1", "--config-file", getenv("LINOID_DBUS_CONFIG"), (char *)NULL);
    _exit(126);
}

static void start_audio(void) {
    const char *binary = getenv("LINOID_PULSE"), *dir = getenv("PULSE_RUNTIME_PATH");
    if (isolated || !binary || !dir) return;
    pid_t parent = getpid();
    audio = fork();
    if (audio) return;
    parent_death(parent);
    int fd = open("/dev/null", O_RDWR | O_CLOEXEC);
    if (setsid() < 0 || fd < 0 || dup2(fd, 0) < 0 || dup2(fd, 1) < 0 || dup2(fd, 2) < 0) _exit(125);
    char modules[4096], config[4096], library[8192];
    if (snprintf(modules, sizeof(modules), "%s/lib", dir) >= (int)sizeof(modules) ||
        snprintf(config, sizeof(config), "%s/start.pa", dir) >= (int)sizeof(config) ||
        snprintf(library, sizeof(library), "%s:%s", modules, getenv("LINOID_LIBRARIES")) >= (int)sizeof(library))
        _exit(125);
    execl(getenv("LOADER"), "ld.so", "--library-path", library, "--preload", getenv("LINOID_PRELOAD"),
          "--argv0", "pulseaudio", binary, "--daemonize=no", "--high-priority=no", "--realtime=no",
          "--use-pid-file=no", "--disable-shm=yes", "--exit-idle-time=-1", "--disallow-module-loading=yes",
          "--disallow-exit=yes", "--log-target=stderr", "-p", modules, "-n", "-F", config, (char *)NULL);
    _exit(126);
}

static void graphical_client(const char *name) {
    if (!*name || strlen(name) > 180 || name[0] == '.' ||
            strspn(name, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.+") != strlen(name)) return;
    char file[4096];
    const char *dirs[] = {getenv("LIBS"), getenv("LINOID_ROOT"), getenv("LINOID_ROOT")};
    const char *paths[] = {"bin", "usr/bin", "opt/linoid/bin"};
    struct stat st;
    for (unsigned i = 0; i < 3; i++) {
        if (snprintf(file, sizeof(file), "%s/%s/%s", dirs[i], paths[i], name) >= (int)sizeof(file)) return;
        if (stat(file, &st) == 0 && S_ISREG(st.st_mode)) break;
        if (i == 2) { fprintf(stderr, "Missing graphical executable: %s\n", name); return; }
    }
    pid_t parent = getpid();
    pid_t child = fork();
    if (child < 0) { perror("launch graphical application"); return; }
    if (child) { fprintf(stderr, "RUN %d %s\n", child, name); return; }
    parent_death(parent);
    if (dup2(graphics, 0) < 0 || dup2(graphics, 1) < 0 || dup2(graphics, 2) < 0) _exit(125);
    signal(SIGPIPE, SIG_DFL);
    // Desktop launchers may be scripts. Use the same shebang-aware exec
    // bridge as the terminal; never interpolate an entry into shell code.
    char magic[2];
    int fd = open(file, O_RDONLY | O_CLOEXEC);
    if (fd < 0) fail("open graphical application");
    bool script = read(fd, magic, sizeof(magic)) == 2 && !memcmp(magic, "#!", 2);
    close(fd);
    if (script) {
        char bash[4096];
        if (snprintf(bash, sizeof(bash), "%s/libbash.so", getenv("PAYLOAD")) >= (int)sizeof(bash)) _exit(126);
        execl(getenv("LOADER"), "ld.so", "--library-path", getenv("LINOID_LIBRARIES"),
              "--preload", getenv("LINOID_PRELOAD"), "--argv0", "bash", bash,
              "--noprofile", "--norc", "-c", "exec \"$1\"", "linoid", file, (char *)NULL);
        fail("launch graphical script");
    }
    execl(getenv("LOADER"), "ld.so", "--library-path", getenv("LINOID_LIBRARIES"),
          "--preload", getenv("LINOID_PRELOAD"), "--argv0", name, file, (char *)NULL);
    fail("launch graphical application");
}

static void start_manager(void) {
    const char *binary = getenv("LINOID_MANAGER");
    if (isolated || !binary) return;
    pid_t parent = getpid();
    manager = fork();
    if (manager < 0) perror("fork user manager");
    if (manager) return;
    parent_death(parent);
    int nullfd = open("/dev/null", O_RDWR | O_CLOEXEC);
    if (setsid() < 0 || nullfd < 0 || dup2(nullfd, 0) < 0 || dup2(nullfd, 1) < 0 || dup2(nullfd, 2) < 0)
        _exit(125);
    execl(getenv("LOADER"), "ld.so", "--library-path", getenv("LINOID_LIBRARIES"), "--preload",
          getenv("LINOID_PATHS"), "--argv0", "linoid-user-manager", binary, (char *)NULL);
    _exit(126);
}

static void stop_manager(void) {
    if (manager <= 0) return;
    kill(manager, SIGTERM);
    for (unsigned i = 0; i < 50; ++i) {
        if (waitpid(manager, NULL, WNOHANG) == manager) {
            manager = 0;
            return;
        }
        usleep(20000);
    }
    kill(manager, SIGKILL);
}

// /proc still shows the ELF loader. Only decode its known option prefix,
// never search through the program's own arguments for a display name.
static const char *program_name(const char *args, size_t size) {
    const char *loader = getenv("LOADER");
    if (!loader || strcmp(args, loader)) return args;
    const char *end = args + size;
    const char *option = args + strlen(args) + 1;
    while (option < end) {
        const char *value = option + strlen(option) + 1;
        if (value >= end || !memchr(value, 0, end - value)) break;
        if (!strcmp(option, "--argv0")) return value;
        if (strcmp(option, "--library-path") && strcmp(option, "--preload")) break;
        option = value + strlen(value) + 1;
    }
    return args;
}

static void processes(int sig) {
    DIR *proc = opendir("/proc");
    if (!proc) {
        perror("list proc");
        return;
    }
    if (!sig) fprintf(stderr, "BEGIN\n");
    struct dirent *entry;
    while ((entry = readdir(proc))) {
        pid_t pid = atoi(entry->d_name);
        if (!owned(pid)) continue;
        if (sig) {
            kill(pid, sig);
            continue;
        }
        char path[64], name[64] = "?";
        snprintf(path, sizeof(path), "/proc/%d/comm", pid);
        FILE *file = fopen(path, "r");
        if (file) {
            if (fgets(name, sizeof(name), file)) name[strcspn(name, "\r\n")] = 0;
            fclose(file);
        }
        if (pid == shell) strcpy(name, "bash");
        else if (!isolated && !strncmp(name, "lib", 3)) {
            snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
            file = fopen(path, "r");
            if (file) {
                char args[2048];
                size_t n = fread(args, 1, sizeof(args) - 1, file);
                args[n] = 0;
                const char *program = program_name(args, n);
                const char *argv0 = strrchr(program, '/');
                argv0 = argv0 ? argv0 + 1 : program;
                if (*argv0) snprintf(name, sizeof(name), "%.63s", argv0);
                fclose(file);
            }
        }
        name[strcspn(name, "\r\n")] = 0;
        snprintf(path, sizeof(path), "/proc/%d/statm", pid);
        unsigned long rss = 0;
        file = fopen(path, "r");
        if (file) {
            if (fscanf(file, "%*u %lu", &rss) != 1) rss = 0;
            fclose(file);
        }
        fprintf(stderr, "PID %d %lu %s\n", pid, rss * (sysconf(_SC_PAGESIZE) / 1024), name);
    }
    closedir(proc);
    if (!sig) fprintf(stderr, "END\n");
}

static void resize(unsigned rows, unsigned cols) {
    if (!rows || !cols || rows > 1000 || cols > 1000) return;
    struct winsize size = {.ws_row = rows, .ws_col = cols};
    if (ioctl(master, TIOCSWINSZ, &size)) perror("resize PTY");
}

static bool copy_output(void) {
    char data[8192];
    ssize_t n = read(master, data, sizeof(data));
    if (n <= 0) return false;
    for (ssize_t offset = 0; offset < n;) {
        ssize_t sent = write(1, data + offset, n - offset);
        if (sent < 0 && errno == EINTR) continue;
        if (sent <= 0) return false;
        offset += sent;
    }
    return true;
}

static void type(const char *data, size_t length) {
    while (length) {
        ssize_t n = write(master, data, length);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            perror("PTY input");
            return;
        }
        data += n;
        length -= n;
    }
}

// stdin is a private control pipe. Guest stdout and stderr share stdout;
// only the supervisor emits events on stderr.
static bool request(char *line) {
    size_t length = strlen(line);
    if (!length) return false;
    switch (*line) {
        case 'I':
            line[length] = '\n';
            type(line + 1, length);
            break;
        case 'K': {
            // Hex framing keeps pasted newlines, NUL and control bytes out of the protocol.
            if (!(length & 1)) break;
            const char *hex = "0123456789abcdef";
            for (size_t i = 1; i < length; i += 2) {
                const char *hi = strchr(hex, line[i]), *lo = strchr(hex, line[i + 1]);
                if (!hi || !lo) return true;
                line[i / 2] = ((hi - hex) << 4) | (lo - hex);
            }
            type(line, length / 2);
            break;
        }
        case 'W': {
            unsigned rows, cols;
            if (sscanf(line + 1, "%u %u", &rows, &cols) == 2) resize(rows, cols);
            break;
        }
        case 'P':
            processes(0);
            break;
        case 'T': {
            pid_t pid = atoi(line + 1);
            if (pid != shell && owned(pid) && kill(pid, SIGTERM)) perror("terminate");
            break;
        }
        case 'C':
            type("\003", 1);
            break;
        case 'R': {
            if (graphics >= 0) { graphical_client(line + 1); break; }
            if (!isolated || line[1] != '/') break;
            pid_t child = fork();
            if (child < 0) perror("launch");
            if (child == 0) {
                int empty[2];
                if (pipe2(empty, O_CLOEXEC)) fail("service stdin");
                close(empty[1]);
                launch(empty[0], line + 1);
            }
            if (child > 0) fprintf(stderr, "RUN %d %s\n", child, line + 1);
            break;
        }
        case 'Q':
            return false;
    }
    return true;
}

static pid_t open_shell(int slave) {
    pid_t parent = getpid();
    pid_t child = fork();
    if (child < 0) fail("fork Bash");
    if (!child) {
        parent_death(parent);
        if (setsid() < 0 || ioctl(slave, TIOCSCTTY, 0)) fail("controlling terminal");
        launch(slave, NULL);
    }
    fprintf(stderr, "SHELL %d\n", child);
    return child;
}

static int supervise(bool graphical) {
    if (prctl(PR_SET_DUMPABLE, 0)) fail("protect control descriptors");
    master = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC | O_NONBLOCK);
    if (master < 0 || grantpt(master) || unlockpt(master)) fail("open PTY");
    char path[128];
    if (ptsname_r(master, path, sizeof(path))) fail("PTY name");
    int slave = open(path, O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (slave < 0) fail("open PTY slave");
    resize(24, 80);
    if (graphical) {
        if (setsid() < 0 || ioctl(slave, TIOCSCTTY, 0)) fail("graphical terminal");
        graphics = slave;
        fprintf(stderr, "DISPLAY %s\n", path);
    } else {
        start_bus();
        start_audio();
        start_manager();
        shell = open_shell(slave);
        close(slave);
    }
    signal(SIGPIPE, SIG_IGN);
    char buffer[4096];
    size_t used = 0;
    struct pollfd sources[] = {{STDIN_FILENO, POLLIN, 0}, {master, POLLIN, 0}};
    for (;;) {
        int status;
        pid_t exited;
        while ((exited = waitpid(-1, &status, WNOHANG)) > 0) {
            int code = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
            fprintf(stderr, "EXIT %d %d\n", exited, code);
            if (exited == audio) {
                audio = 0;
                fprintf(stderr, "Audio server exited (%d)\n", code);
            }
            if (exited == bus) {
                bus = 0;
                fprintf(stderr, "BUS Stopped\n");
                fprintf(stderr, "Session bus exited (%d)\n", code);
            }
            if (exited == manager) {
                fprintf(stderr, "User manager exited (%d)\n", code);
                manager = 0;
            }
            if (exited == shell) {
                if (!isolated && getenv("LINOID_KEEP_RUNTIME") && code == 0) {
                    int next = open(path, O_RDWR | O_NOCTTY | O_CLOEXEC);
                    if (next < 0) fail("reopen PTY");
                    shell = open_shell(next);
                    close(next);
                    sources[1].fd = master;
                    continue;
                }
                stop_manager();
                if (!isolated) processes(SIGKILL);
                while (copy_output()) {}
                return code;
            }
        }
        int result = poll(sources, 2, 250);
        if (!result || (result < 0 && errno == EINTR)) continue;
        if (result < 0) fail("poll");
        if (sources[1].revents && !copy_output()) sources[1].fd = -1;
        if (!sources[0].revents) continue;
        ssize_t count = read(0, buffer + used, sizeof(buffer) - used);
        if (count <= 0) break;
        used += count;
        char *end;
        while ((end = memchr(buffer, '\n', used))) {
            *end = 0;
            if (!request(buffer)) goto stop;
            size_t consumed = end + 1 - buffer;
            used -= consumed;
            memmove(buffer, end + 1, used);
        }
    }
stop:
    if (graphical) signal(SIGHUP, SIG_IGN);
    if (bus > 0) kill(bus, SIGTERM);
    if (audio > 0) kill(audio, SIGTERM);
    close(master);
    stop_manager();
    processes(SIGTERM);
    usleep(150000);
    processes(SIGKILL);
    return 0;
}

int main(int argc, char **argv) {
    if (argc != 2 || getuid() == 0 || geteuid() != getuid() || getgid() == 0) return 126;
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0)) fail("no_new_privs");
    if (!strcmp(argv[1], "console")) return supervise(false);
    if (!strcmp(argv[1], "graphics") && getenv("LINOID_LIBRARIES")) return supervise(true);
    if (strcmp(argv[1], "isolated") && strcmp(argv[1], "probe")) return 126;
    isolated = true;
    namespaces();
    if (!strcmp(argv[1], "probe")) return 0;
    pid_t init = fork();
    if (init < 0) fail("fork init");
    if (init == 0) {
        parent_death(0); // The parent is outside the new PID namespace.
        enter_root();
        return supervise(false);
    }
    int status;
    if (waitpid(init, &status, 0) < 0) fail("wait init");
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}
