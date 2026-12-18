/*
 * Slow path for first local-exec TLS access on a thread.
 * Called from per-site trampolines via `blr x30`.
 * Preserves ALL caller-visible registers (x1..x18, x29, x30, q0..q7, q16..q31, NZCV)
 * and returns the thread's glibc TLS base pointer in x0.
 * (Caller trampoline saves/restores x0 and x30 around the `blr`.)
 */
    .text
    .align 4
    .global fa_tls_slow
    .hidden fa_tls_slow
    .type fa_tls_slow, %function
fa_tls_slow:
    /* Save GPRs: x1..x18, x29, x30 (20 regs = 160 bytes) + NZCV slot (16 bytes) */
    stp x29, x30, [sp, #-176]!
    mov x29, sp
    stp x1,  x2,  [sp, #16]
    stp x3,  x4,  [sp, #32]
    stp x5,  x6,  [sp, #48]
    stp x7,  x8,  [sp, #64]
    stp x9,  x10, [sp, #80]
    stp x11, x12, [sp, #96]
    stp x13, x14, [sp, #112]
    stp x15, x16, [sp, #128]
    stp x17, x18, [sp, #144]
    mrs x16, nzcv
    str x16, [sp, #160]

    /* Save caller-saved SIMD/FP registers: q0..q7, q16..q31 (24 * 16 = 384 bytes) */
    sub sp, sp, #384
    stp q0,  q1,  [sp, #0]
    stp q2,  q3,  [sp, #32]
    stp q4,  q5,  [sp, #64]
    stp q6,  q7,  [sp, #96]
    stp q16, q17, [sp, #128]
    stp q18, q19, [sp, #160]
    stp q20, q21, [sp, #192]
    stp q22, q23, [sp, #224]
    stp q24, q25, [sp, #256]
    stp q26, q27, [sp, #288]
    stp q28, q29, [sp, #320]
    stp q30, q31, [sp, #352]

    bl fa_tls_alloc

    /* Restore SIMD/FP registers */
    ldp q0,  q1,  [sp, #0]
    ldp q2,  q3,  [sp, #32]
    ldp q4,  q5,  [sp, #64]
    ldp q6,  q7,  [sp, #96]
    ldp q16, q17, [sp, #128]
    ldp q18, q19, [sp, #160]
    ldp q20, q21, [sp, #192]
    ldp q22, q23, [sp, #224]
    ldp q24, q25, [sp, #256]
    ldp q26, q27, [sp, #288]
    ldp q28, q29, [sp, #320]
    ldp q30, q31, [sp, #352]
    add sp, sp, #384

    /* Restore NZCV before restoring x16 */
    ldr x16, [sp, #160]
    msr nzcv, x16
    ldp x1,  x2,  [sp, #16]
    ldp x3,  x4,  [sp, #32]
    ldp x5,  x6,  [sp, #48]
    ldp x7,  x8,  [sp, #64]
    ldp x9,  x10, [sp, #80]
    ldp x11, x12, [sp, #96]
    ldp x13, x14, [sp, #112]
    ldp x15, x16, [sp, #128]
    ldp x17, x18, [sp, #144]
    ldp x29, x30, [sp], #176
    ret
    .size fa_tls_slow, .-fa_tls_slow

    .section .note.GNU-stack,"",%progbits
