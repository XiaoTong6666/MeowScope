/*
 * Copyright 2026-2027 XiaoTong6666
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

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
