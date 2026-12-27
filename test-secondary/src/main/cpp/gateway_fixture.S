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
