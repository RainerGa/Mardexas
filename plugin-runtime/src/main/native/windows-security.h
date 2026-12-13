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

static void *token_information(HANDLE token, TOKEN_INFORMATION_CLASS type) {
    DWORD size = 0;
    if (GetTokenInformation(token, type, NULL, 0, &size)
        || GetLastError() != ERROR_INSUFFICIENT_BUFFER || size == 0 || size > 65536) return NULL;
    void *info = HeapAlloc(GetProcessHeap(), HEAP_ZERO_MEMORY, size);
    if (info != NULL && !GetTokenInformation(token, type, info, size, &size)) {
        HeapFree(GetProcessHeap(), 0, info);
        return NULL;
    }
    return info;
}

static BOOL probe_package_access(HANDLE token, const wchar_t *sid, BOOL *allowed) {
    wchar_t acl[256];
    if (swprintf(acl, 256, L"O:SYG:SYD:(A;;0x1;;;WD)(A;;0x1;;;%ls)", sid) <= 0) return FALSE;
    PSECURITY_DESCRIPTOR security = NULL;
    if (!ConvertStringSecurityDescriptorToSecurityDescriptorW(acl, SDDL_REVISION_1, &security, NULL)) return FALSE;
    GENERIC_MAPPING mapping = {1, 2, 4, 7};
    PRIVILEGE_SET privileges = {0};
    DWORD size = sizeof(privileges), granted = 0;
    BOOL checked = AccessCheck(security, token, 1, &mapping, &privileges, &size, &granted, allowed);
    LocalFree(security);
    return checked;
}

/* The JDK's embedded assembly manifest needs Windows SideBySide registry reads.
 * Obtain the named Windows capability from the OS in both supervisor and guard. */
static PSID registry_read_sid(void) {
    PSID *groups = NULL, *capabilities = NULL, sid = NULL;
    DWORD groupCount = 0, count = 0;
    if (!DeriveCapabilitySidsFromName(L"registryRead", &groups, &groupCount, &capabilities, &count)) return NULL;
    for (DWORD i = 0; i < groupCount; i++) LocalFree(groups[i]);
    LocalFree(groups);
    if (count == 1) {
        sid = capabilities[0];
    } else {
        for (DWORD i = 0; i < count; i++) LocalFree(capabilities[i]);
    }
    LocalFree(capabilities);
    return sid;
}

static BOOL sandbox_token(HANDLE process, PSID expectedSid) {
    HANDLE token = NULL, impersonation = NULL;
    DWORD size = 0, app = 0;
    BOOL valid = FALSE, packageAllowed = FALSE, allPackagesAllowed = FALSE;
    TOKEN_APPCONTAINER_INFORMATION *container = NULL;
    TOKEN_GROUPS *groups = NULL;
    PSID registryRead = NULL;
    LPWSTR sid = NULL;
    if (!OpenProcessToken(process, TOKEN_QUERY | TOKEN_DUPLICATE, &token)) return FALSE;
    if (!GetTokenInformation(token, TokenIsAppContainer, &app, sizeof(app), &size) || app != 1) goto done;
    container = (TOKEN_APPCONTAINER_INFORMATION *)token_information(token, TokenAppContainerSid);
    groups = (TOKEN_GROUPS *)token_information(token, TokenCapabilities);
    registryRead = registry_read_sid();
    if (groups == NULL || groups->GroupCount != 1 || registryRead == NULL
        || !EqualSid(groups->Groups[0].Sid, registryRead)
        || !(groups->Groups[0].Attributes & SE_GROUP_ENABLED)
        || container == NULL || container->TokenAppContainer == NULL
        || !IsValidSid(container->TokenAppContainer)
        || (expectedSid != NULL && !EqualSid(container->TokenAppContainer, expectedSid))) goto done;
    /* Check effective LPAC access even on Windows versions that reject the LPAC token query. */
    valid = DuplicateToken(token, SecurityIdentification, &impersonation)
        && ConvertSidToStringSidW(container->TokenAppContainer, &sid)
        && probe_package_access(impersonation, sid, &packageAllowed) && packageAllowed
        && probe_package_access(impersonation, L"AC", &allPackagesAllowed) && !allPackagesAllowed;
done:
    LocalFree(registryRead);
    if (sid != NULL) LocalFree(sid);
    if (impersonation != NULL) CloseHandle(impersonation);
    if (groups != NULL) HeapFree(GetProcessHeap(), 0, groups);
    if (container != NULL) HeapFree(GetProcessHeap(), 0, container);
    CloseHandle(token);
    if (!valid) SetLastError(ERROR_ACCESS_DENIED);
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
