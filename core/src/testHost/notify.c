#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

int main(void) {
    const char *socket_path = getenv("NOTIFY_SOCKET");
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    if (!socket_path || strlen(socket_path) >= sizeof(addr.sun_path)) return 1;
    strcpy(addr.sun_path, socket_path);
    int fd = socket(AF_UNIX, SOCK_DGRAM, 0);
    FILE *file = fopen("test-pids", "w");
    if (!file) return 2;
    fprintf(file, "%d\n", getpid());
    fclose(file);
    if (sendto(fd, "READY=1", 7, 0, (struct sockaddr *)&addr, sizeof(addr)) != 7) return 3;
    close(fd);
    sleep(30);
    return 0;
}
