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

// Fixed 5-word raw Linux gateway: returns negative errno without modifying libc errno.
.text
#if defined(__aarch64__)
.p2align 2
.global meowscope_fixture_gateway
.type meowscope_fixture_gateway,%function
meowscope_fixture_gateway:
    hint #34
    mov x8,x0
    mov x0,x1
    mov x1,x2
    mov x2,x3
    mov x3,x4
    svc #0
    ret
.size meowscope_fixture_gateway, .-meowscope_fixture_gateway
#elif defined(__x86_64__)
.p2align 4
.global meowscope_fixture_gateway
.type meowscope_fixture_gateway,@function
meowscope_fixture_gateway:
    endbr64
    movq %rdi,%rax
    movq %rsi,%rdi
    movq %rdx,%rsi
    movq %rcx,%rdx
    movq %r8,%r10
    syscall
    ret
.size meowscope_fixture_gateway, .-meowscope_fixture_gateway
#endif
.section .note.GNU-stack,"",%progbits
