/*
 * Runs as root inside the Android emulator and plugs simulated boards into its USB port.
 *
 * The emulator's kernel has the USB/IP client driver (vhci_hcd): given a connected TCP socket, it treats
 * whatever is on the other end as a USB device. This keeps one connection to boardsim.py waiting. When the
 * simulator wants to plug a board in, it sends the port and speed on that connection; the socket is then
 * handed to the kernel, and a fresh connection is made for the next plug. Closing the socket on the
 * simulator's side unplugs the board.
 *
 * usage: agent <host> <port>
 */
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/tcp.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

#define ATTACH "/sys/devices/platform/vhci_hcd.0/attach"

static int read_all(int fd, void *into, size_t n) {
    char *at = into;
    while (n > 0) {
        ssize_t got = read(fd, at, n);
        if (got <= 0) return -1;
        at += got; n -= (size_t)got;
    }
    return 0;
}

int main(int argc, char **argv) {
    if (argc < 3) { fprintf(stderr, "usage: agent <host> <port>\n"); return 2; }
    struct sockaddr_in to = { .sin_family = AF_INET, .sin_port = htons((uint16_t)atoi(argv[2])) };
    inet_pton(AF_INET, argv[1], &to.sin_addr);
    unsigned devid = 0x10002;
    for (;;) {
        int fd = socket(AF_INET, SOCK_STREAM, 0);
        /* or a try made while the emulator changes networks is waited on for minutes */
        struct timeval patience = { 2, 0 }, none = { 0, 0 };
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &patience, sizeof patience);
        if (connect(fd, (struct sockaddr *)&to, sizeof to) != 0) { close(fd); usleep(300000); continue; }
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &none, sizeof none);
        int one = 1;
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
        setsockopt(fd, SOL_SOCKET, SO_KEEPALIVE, &one, sizeof one);
        uint32_t ask[2];                              /* port and speed, network byte order */
        if (read_all(fd, ask, sizeof ask) != 0) { close(fd); usleep(300000); continue; }
        char line[96];
        int n = snprintf(line, sizeof line, "%u %d %u %u", ntohl(ask[0]), fd, devid++, ntohl(ask[1]));
        int sys = open(ATTACH, O_WRONLY);
        if (sys < 0 || write(sys, line, (size_t)n) != n) fprintf(stderr, "attach \"%s\" failed: %s\n", line, strerror(errno));
        else fprintf(stderr, "attached \"%s\"\n", line);
        if (sys >= 0) close(sys);
        close(fd);                                    /* the kernel holds its own reference */
    }
}
