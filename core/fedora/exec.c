#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <spawn.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

extern const char *translate(const char *path, char *buffer);

// Reuse the console loader for children. Never interpret argv as a shell command.
struct launch {
    pid_t *pid;
    const posix_spawn_file_actions_t *actions;
    const posix_spawnattr_t *attrs;
    bool spawn;
};

static int invoke(const struct launch *op, const char *file, char *const args[], char *const env[]) {
    if (op->spawn) {
        __typeof__(&posix_spawn) spawn = dlsym(RTLD_NEXT, "posix_spawn");
        return spawn(op->pid, file, op->actions, op->attrs, args, env);
    }
    __typeof__(&execve) execute = dlsym(RTLD_NEXT, "execve");
    execute(file, args, env);
    return errno;
}

static int resolve(const char *file, bool search, char path[PATH_MAX]) {
    const char *list = search && !strchr(file, '/') ? getenv("PATH") : NULL;
    int error = ENOENT;
    if (!*file) return error;
    do {
        size_t len = list ? strcspn(list, ":") : 0;
        if (len + strlen(file) + 2 > PATH_MAX) return ENAMETOOLONG;
        if (len) snprintf(path, PATH_MAX, "%.*s/%s", (int)len, list, file);
        else strcpy(path, file);
        struct stat st;
        if (!stat(path, &st)) {
            if (S_ISREG(st.st_mode) && (st.st_mode & 0111)) return 0;
            error = EACCES;
        } else if (errno != ENOENT && errno != ENOTDIR) {
            error = errno;
        }
        if (!list || !list[len]) break;
        list += len + 1;
    } while (true);
    return error;
}

static int launch(const struct launch *op, const char *file, bool search, char *const args[],
                  char *const env[], unsigned depth) {
    const char *loader = getenv("LOADER"), *libs = getenv("LIBS");
    const char *root = getenv("LINOID_ROOT"), *paths = getenv("LINOID_PATHS");
    if (depth > 4) return ELOOP;
    if (!loader || !libs || !root || !paths || !*loader) return ENOENT;
    char path[PATH_MAX];
    int error = resolve(file, search, path);
    if (error) return error;
    if (!strcmp(path, loader)) return invoke(op, loader, args, env);
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0) return errno;
    char header[257] = {0};
    ssize_t n = read(fd, header, sizeof(header) - 1);
    error = errno;
    close(fd);
    if (n < 0) return error;
    // The dynamic loader opens its argv itself, outside the path wrappers.
    char buffer[PATH_MAX];
    const char *physical = translate(path, buffer);
    if (!physical) return errno;
    size_t count = 0;
    while (args[count]) ++count;
    char **command = calloc(count + 12, sizeof(char *));
    if (!command) return ENOMEM;
    size_t i = 0;
    if (header[0] == '#' && header[1] == '!') {
        char *end = strchr(header, '\n');
        if (!end && n == 256) { free(command); return ENOEXEC; }
        if (end) *end = 0;
        char *interpreter = header + 2 + strspn(header + 2, " \t");
        char *option = interpreter + strcspn(interpreter, " \t");
        if (*option) {
            *option++ = 0;
            option += strspn(option, " \t");
        }
        command[i++] = interpreter;
        if (*option) command[i++] = option;
        command[i++] = path;
        for (size_t j = 1; j < count; ++j) command[i++] = args[j];
        error = launch(op, interpreter, false, command, env, depth + 1);
    } else if (n >= 4 && !memcmp(header, "\177ELF", 4)) {
        char library[PATH_MAX * 4], preload[PATH_MAX * 2];
        const char *nss = getenv("LINOID_NSS");
        const char *configured = getenv("LINOID_LIBRARIES");
        // --library-path replaces LD_LIBRARY_PATH. Keep private libraries
        // supplied by the parent for a child (e.g. Firefox's sandbox).
        const char *extra = NULL;
        for (size_t j = 0; env && env[j]; ++j) {
            if (!strncmp(env[j], "LD_LIBRARY_PATH=", 16)) {
                extra = env[j] + 16;
                break;
            }
        }
        int length = configured ? snprintf(library, sizeof(library), "%s", configured)
                : snprintf(library, sizeof(library), "%s:%s/usr/lib64:%s/opt/linoid/lib64:%s/opt/linoid/lib",
                           libs, root, root, root);
        if (extra && *extra && (size_t)length < sizeof(library)) {
            if (strlen(extra) + (size_t)length + 2 > sizeof(library)) {
                free(command);
                return ENAMETOOLONG;
            }
            library[length++] = ':';
            strcpy(library + length, extra);
        }
        int size = snprintf(preload, sizeof(preload), "%s%s%s", paths, nss ? ":" : "", nss ?: "");
        if ((size_t)length >= sizeof(library) || (size_t)size >= sizeof(preload)) {
            free(command);
            return ENAMETOOLONG;
        }
        command[i++] = (char *)loader;
        command[i++] = "--library-path";
        command[i++] = library;
        command[i++] = "--preload";
        command[i++] = preload;
        command[i++] = "--argv0";
        command[i++] = args[0] ?: path;
        command[i++] = (char *)physical;
        char journal[PATH_MAX];
        const char *directory = getenv("LINOID_JOURNAL");
        if (directory && !strncmp(physical, libs, strlen(libs))) {
            const char *tool = physical + strlen(libs);
            if (!strcmp(tool, "/bin/journalctl")) {
                if (snprintf(journal, sizeof(journal), "--file=%s/*.journal", directory) >= PATH_MAX) {
                    free(command);
                    return ENAMETOOLONG;
                }
                command[i++] = journal;
            }
        }
        for (size_t j = 1; j < count; ++j) command[i++] = args[j];
        error = invoke(op, loader, command, env);
    } else error = ENOEXEC;
    free(command);
    return error;
}

int execve(const char *file, char *const args[], char *const env[]) {
    errno = launch(&(struct launch){0}, file, false, args, env, 0);
    return -1;
}

int execvpe(const char *file, char *const args[], char *const env[]) {
    errno = launch(&(struct launch){0}, file, true, args, env, 0);
    return -1;
}

int execv(const char *file, char *const args[]) { return execve(file, args, environ); }
int execvp(const char *file, char *const args[]) { return execvpe(file, args, environ); }

int posix_spawn(pid_t *pid, const char *file, const posix_spawn_file_actions_t *actions,
                const posix_spawnattr_t *attrs, char *const args[], char *const env[]) {
    return launch(&(struct launch){pid, actions, attrs, true}, file, false, args, env, 0);
}

int posix_spawnp(pid_t *pid, const char *file, const posix_spawn_file_actions_t *actions,
                 const posix_spawnattr_t *attrs, char *const args[], char *const env[]) {
    return launch(&(struct launch){pid, actions, attrs, true}, file, true, args, env, 0);
}
