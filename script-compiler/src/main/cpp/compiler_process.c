#include <signal.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <unistd.h>

// Compile and link are separate invocations with integrated cc1/assembler, so neither
// command starts another executable. A compiler service death must also stop this child.
int main(int argc, char **argv) {
    if (argc < 3) return 125;
    char *end = NULL;
    long parent = strtol(argv[1], &end, 10);
    if (!end || *end || parent <= 1) return 125;
    if (prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != parent) return 125;
    execv(argv[2], argv + 2);
    return 126;
}
