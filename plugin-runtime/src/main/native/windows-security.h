/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
#ifndef MARDEXAS_WINDOWS_SECURITY_H
#define MARDEXAS_WINDOWS_SECURITY_H
#define WIN32_LEAN_AND_MEAN
#define _WIN32_WINNT 0x0A00
#include <windows.h>
#include <userenv.h>
#include <aclapi.h>
#include <sddl.h>
#include <stdint.h>
#include <stdio.h>
#include <wchar.h>

#define SANDBOX_MEMORY ((SIZE_T)512 * 1024 * 1024)
#define SANDBOX_FLAGS (JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE | JOB_OBJECT_LIMIT_ACTIVE_PROCESS | \
    JOB_OBJECT_LIMIT_JOB_MEMORY | JOB_OBJECT_LIMIT_PROCESS_MEMORY | JOB_OBJECT_LIMIT_PRIORITY_CLASS | \
    JOB_OBJECT_LIMIT_DIE_ON_UNHANDLED_EXCEPTION | JOB_OBJECT_LIMIT_AFFINITY)

static BOOL sandbox_token(HANDLE process) {
    HANDLE token = NULL;
    DWORD size = 0, app = 0, lpac = 0;
    BOOL valid = FALSE;
    if (!OpenProcessToken(process, TOKEN_QUERY, &token)) return FALSE;
    if (!GetTokenInformation(token, TokenIsAppContainer, &app, sizeof(app), &size) || app != 1
        || !GetTokenInformation(token, TokenIsLessPrivilegedAppContainer, &lpac, sizeof(lpac), &size) || lpac != 1) goto done;
    GetTokenInformation(token, TokenCapabilities, NULL, 0, &size);
    if (size == 0 || size > 65536) goto done;
    TOKEN_GROUPS *groups = (TOKEN_GROUPS *)HeapAlloc(GetProcessHeap(), HEAP_ZERO_MEMORY, size);
    if (groups == NULL) goto done;
    valid = GetTokenInformation(token, TokenCapabilities, groups, size, &size) && groups->GroupCount == 0;
    HeapFree(GetProcessHeap(), 0, groups);
done:
    CloseHandle(token);
    return valid;
}

static BOOL sandbox_job(HANDLE job) {
    JOBOBJECT_EXTENDED_LIMIT_INFORMATION limits = {0};
    JOBOBJECT_CPU_RATE_CONTROL_INFORMATION cpu = {0};
    JOBOBJECT_BASIC_UI_RESTRICTIONS ui = {0};
    if (!QueryInformationJobObject(job, JobObjectExtendedLimitInformation, &limits, sizeof(limits), NULL)
        || !QueryInformationJobObject(job, JobObjectCpuRateControlInformation, &cpu, sizeof(cpu), NULL)
        || !QueryInformationJobObject(job, JobObjectBasicUIRestrictions, &ui, sizeof(ui), NULL)) return FALSE;
    DWORD flags = limits.BasicLimitInformation.LimitFlags;
    return (flags & SANDBOX_FLAGS) == SANDBOX_FLAGS
        && (flags & (JOB_OBJECT_LIMIT_BREAKAWAY_OK | JOB_OBJECT_LIMIT_SILENT_BREAKAWAY_OK)) == 0
        && limits.BasicLimitInformation.ActiveProcessLimit == 1
        && limits.BasicLimitInformation.PriorityClass == IDLE_PRIORITY_CLASS
        && limits.JobMemoryLimit > 0 && limits.JobMemoryLimit <= SANDBOX_MEMORY
        && limits.ProcessMemoryLimit > 0 && limits.ProcessMemoryLimit <= SANDBOX_MEMORY
        && (cpu.ControlFlags & (JOB_OBJECT_CPU_RATE_CONTROL_ENABLE | JOB_OBJECT_CPU_RATE_CONTROL_HARD_CAP))
            == (JOB_OBJECT_CPU_RATE_CONTROL_ENABLE | JOB_OBJECT_CPU_RATE_CONTROL_HARD_CAP)
        && GetActiveProcessorCount(ALL_PROCESSOR_GROUPS) > 0
        && cpu.CpuRate > 0 && cpu.CpuRate <= 2000 / GetActiveProcessorCount(ALL_PROCESSOR_GROUPS)
        && limits.BasicLimitInformation.Affinity != 0
        && (limits.BasicLimitInformation.Affinity & (limits.BasicLimitInformation.Affinity - 1)) == 0
        && ui.UIRestrictionsClass == 0xFF;
}
#endif
