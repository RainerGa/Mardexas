/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
#define _GNU_SOURCE
#include <jni.h>
#include <errno.h>
#include <stddef.h>
#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <sched.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <unistd.h>

#if defined(__x86_64__)
#define EXPECTED_ARCH AUDIT_ARCH_X86_64
#elif defined(__aarch64__)
#define EXPECTED_ARCH AUDIT_ARCH_AARCH64
#else
#error Unsupported sandbox architecture
#endif
#define DENY(nr) BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, (nr), 0, 1), \
                 BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EPERM)

JNIEXPORT void JNICALL
Java_de_richmarkdown_plugins_runtime_NativeSandbox_install(JNIEnv *env, jclass type) {
    (void) type;
    errno = 0;
    if (getpriority(PRIO_PROCESS, 0) != 19 || errno != 0 || sched_getscheduler(0) != SCHED_IDLE) {
        jclass failure = (*env)->FindClass(env, "java/lang/SecurityException");
        if (failure != NULL) (*env)->ThrowNew(env, failure, "Mandatory background priority unavailable");
        return;
    }
    struct sock_filter filter[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, arch)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, EXPECTED_ARCH, 1, 0),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_KILL_PROCESS),
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
#if defined(__x86_64__)
        /* Reject the x32 syscall ABI as well as other audit architectures. */
        BPF_JUMP(BPF_JMP | BPF_JSET | BPF_K, 0x40000000U, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_KILL_PROCESS),
#endif
        DENY(__NR_execve), DENY(__NR_execveat),
#ifdef __NR_fork
        DENY(__NR_fork), DENY(__NR_vfork),
#endif
        /* clone3 has pointer-based arguments. ENOSYS forces glibc's inspectable clone fallback. */
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_clone3, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | ENOSYS),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_clone, 0, 4),
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, args[0])),
        BPF_JUMP(BPF_JMP | BPF_JSET | BPF_K, CLONE_THREAD, 1, 0),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ERRNO | EPERM),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        DENY(__NR_unshare), DENY(__NR_setns), DENY(__NR_mount), DENY(__NR_umount2),
        /* Plugin-created JVM threads inherit background priority and cannot change scheduling. */
        DENY(__NR_setpriority), DENY(__NR_sched_setscheduler), DENY(__NR_sched_setparam),
        DENY(__NR_sched_setattr),
        DENY(__NR_pivot_root), DENY(__NR_chroot),
        DENY(__NR_socket), DENY(__NR_socketpair),
        DENY(__NR_ptrace), DENY(__NR_process_vm_readv), DENY(__NR_process_vm_writev),
        DENY(__NR_pidfd_getfd), DENY(__NR_bpf), DENY(__NR_perf_event_open),
        DENY(__NR_userfaultfd), DENY(__NR_open_by_handle_at),
        DENY(__NR_io_uring_setup), DENY(__NR_io_uring_enter), DENY(__NR_io_uring_register),
        DENY(__NR_keyctl), DENY(__NR_add_key), DENY(__NR_request_key),
        DENY(__NR_init_module), DENY(__NR_finit_module), DENY(__NR_delete_module),
        DENY(__NR_reboot), DENY(__NR_kexec_load),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW)
    };
    struct sock_fprog program = { .len = sizeof(filter) / sizeof(filter[0]), .filter = filter };
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0 ||
            syscall(__NR_seccomp, SECCOMP_SET_MODE_FILTER, SECCOMP_FILTER_FLAG_TSYNC, &program) != 0) {
        jclass failure = (*env)->FindClass(env, "java/lang/SecurityException");
        if (failure != NULL) (*env)->ThrowNew(env, failure, "Mandatory syscall isolation unavailable");
    }
}
