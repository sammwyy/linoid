#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/capability.h>
#include <linux/securebits.h>
#include <poll.h>
#include <pwd.h>
#include <sched.h>
#include <signal.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>

static bool isolated;
static pid_t shell;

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
    const char *devices[] = {"dev/null", "dev/zero", "dev/urandom"};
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
    if (dup2(input, STDIN_FILENO) < 0 || dup2(STDOUT_FILENO, STDERR_FILENO) < 0)
        fail("redirect");
    signal(SIGPIPE, SIG_DFL);
    if (program) {
        execl(program, program, (char *)NULL);
        fail(program);
    }
    if (isolated) {
        if (chdir("/root")) fail("home");
        execl("/bin/bash", "bash", "--noprofile", "--norc", "-i", (char *)NULL);
    } else {
        struct passwd *user = getpwuid(getuid());
        if (user) setenv("USER", user->pw_name, 1);
        char bash[4096];
        const char *loader = getenv("LOADER");
        if (!loader || !getenv("PAYLOAD") || !getenv("LIBS") || !getenv("CONSOLE_RC")) _exit(126);
        snprintf(bash, sizeof(bash), "%s/libbash.so", getenv("PAYLOAD"));
        execl(loader, loader, "--library-path", getenv("LIBS"), "--argv0", "bash",
              bash, "--noprofile", "--rcfile", getenv("CONSOLE_RC"), "-i", (char *)NULL);
    }
    fail("exec Fedora Bash");
}

static bool owned(pid_t pid) {
    return pid > 1 && pid != getpid() && (isolated || getpgid(pid) == shell);
}

static void processes(void) {
    DIR *proc = opendir("/proc");
    if (!proc) {
        perror("list proc");
        return;
    }
    fprintf(stderr, "BEGIN\n");
    struct dirent *entry;
    while ((entry = readdir(proc))) {
        pid_t pid = atoi(entry->d_name);
        if (!owned(pid)) continue;
        char path[64], name[32] = "?";
        snprintf(path, sizeof(path), "/proc/%d/comm", pid);
        FILE *file = fopen(path, "r");
        if (file) {
            if (fgets(name, sizeof(name), file)) name[strcspn(name, "\r\n")] = 0;
            fclose(file);
        }
        fprintf(stderr, "PID %d %s\n", pid, name);
    }
    closedir(proc);
    fprintf(stderr, "END\n");
}

// stdin is a private control pipe. Guest stdout and stderr share stdout;
// only the supervisor emits events on stderr.
static bool request(char *line, int input) {
    size_t length = strlen(line);
    if (!length) return false;
    switch (*line) {
        case 'I':
            line[length] = '\n';
            if (write(input, line + 1, length) != (ssize_t)length) perror("shell input");
            break;
        case 'P':
            processes();
            break;
        case 'T': {
            pid_t pid = atoi(line + 1);
            if (owned(pid) && kill(pid, SIGTERM)) perror("terminate");
            break;
        }
        case 'C':
            if (kill(-shell, SIGINT)) perror("interrupt");
            break;
        case 'R': {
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

static int supervise(void) {
    if (prctl(PR_SET_DUMPABLE, 0)) fail("protect control descriptors");
    int channel[2];
    if (pipe2(channel, O_CLOEXEC)) fail("shell pipe");
    pid_t parent = getpid();
    shell = fork();
    if (shell < 0) fail("fork Bash");
    if (!shell) {
        parent_death(parent);
        if (setpgid(0, 0)) fail("shell process group");
        launch(channel[0], NULL);
    }
    close(channel[0]);
    if (fcntl(channel[1], F_SETFL, O_NONBLOCK)) fail("nonblocking input");
    signal(SIGPIPE, SIG_IGN);
    fprintf(stderr, "SHELL %d\n", shell);
    char buffer[4096];
    size_t used = 0;
    struct pollfd control = {STDIN_FILENO, POLLIN, 0};
    for (;;) {
        int status;
        pid_t exited;
        while ((exited = waitpid(-1, &status, WNOHANG)) > 0) {
            int code = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
            fprintf(stderr, "EXIT %d %d\n", exited, code);
            if (exited == shell) {
                if (!isolated) kill(-shell, SIGKILL);
                return code;
            }
        }
        int result = poll(&control, 1, 250);
        if (!result || (result < 0 && errno == EINTR)) continue;
        ssize_t count = read(0, buffer + used, sizeof(buffer) - used);
        if (count <= 0) break;
        used += count;
        char *end;
        while ((end = memchr(buffer, '\n', used))) {
            *end = 0;
            if (!request(buffer, channel[1])) goto stop;
            size_t consumed = end + 1 - buffer;
            used -= consumed;
            memmove(buffer, end + 1, used);
        }
    }
stop:
    close(channel[1]);
    kill(-shell, SIGHUP);
    if (isolated) kill(-1, SIGTERM);
    usleep(150000);
    kill(-shell, SIGKILL);
    return 0;
}

int main(int argc, char **argv) {
    if (argc != 2 || getuid() == 0 || geteuid() != getuid() || getgid() == 0) return 126;
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0)) fail("no_new_privs");
    if (!strcmp(argv[1], "console")) return supervise();
    if (strcmp(argv[1], "isolated") && strcmp(argv[1], "probe")) return 126;
    isolated = true;
    namespaces();
    if (!strcmp(argv[1], "probe")) return 0;
    pid_t init = fork();
    if (init < 0) fail("fork init");
    if (init == 0) {
        parent_death(0); // The parent is outside the new PID namespace.
        enter_root();
        return supervise();
    }
    int status;
    if (waitpid(init, &status, 0) < 0) fail("wait init");
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}
