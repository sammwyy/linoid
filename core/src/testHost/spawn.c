#define _GNU_SOURCE
#include <errno.h>
#include <spawn.h>
#include <stdio.h>
#include <sys/wait.h>
#include <unistd.h>

int main(void) {
    pid_t child;
    char *args[] = {"bash", "-c", "test \"$1\" = 'a b' && exit 42", "bash", "a b", NULL};
    if (posix_spawnp(&child, "bash", NULL, NULL, args, environ)) return 1;
    int status;
    if (waitpid(child, &status, 0) < 0 || !WIFEXITED(status) || WEXITSTATUS(status) != 42) return 2;
    if (posix_spawn(&child, "/bin/no-such-tool", NULL, NULL, args, environ) != ENOENT) return 3;
    puts("spawn-ok");
    return 0;
}
