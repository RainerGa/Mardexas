/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
#include "windows-security.h"
#include <tlhelp32.h>
#include <string.h>

#ifndef PROC_THREAD_ATTRIBUTE_ALL_APPLICATION_PACKAGES_POLICY
#define PROC_THREAD_ATTRIBUTE_ALL_APPLICATION_PACKAGES_POLICY ProcThreadAttributeValue(15, FALSE, TRUE, FALSE)
#endif
#ifndef PROCESS_CREATION_ALL_APPLICATION_PACKAGES_OPT_OUT
#define PROCESS_CREATION_ALL_APPLICATION_PACKAGES_OPT_OUT 1
#endif

/* Only a canonical fresh stage UUID can name a job. No plugin-provided name is accepted. */
static BOOL job_name(const wchar_t *stage, wchar_t *name, size_t count) {
    const wchar_t *leaf = wcsrchr(stage, L'\\');
    if (leaf == NULL || wcslen(++leaf) != 43 || wcsncmp(leaf, L"runner-", 7) != 0) return FALSE;
    for (size_t i = 7; i < 43; i++) {
        BOOL dash = i == 15 || i == 20 || i == 25 || i == 30;
        if (dash ? leaf[i] != L'-' : !((leaf[i] >= L'0' && leaf[i] <= L'9') || (leaf[i] >= L'a' && leaf[i] <= L'f'))) return FALSE;
    }
    return swprintf(name, count, L"Local\\Mardexas-%ls", leaf) > 0;
}

/* Protected DACLs override inherited grants. OWNER RIGHTS suppresses implicit owner WRITE_DAC.
 * Host user and SYSTEM retain full rights; the fresh restricted SID gets read/execute only. */
static BOOL descriptor(PSID app, PSECURITY_DESCRIPTOR *result) {
    HANDLE token = NULL;
    DWORD bytes = 0;
    LPWSTR owner = NULL, container = NULL;
    BOOL valid = FALSE;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) return FALSE;
    GetTokenInformation(token, TokenUser, NULL, 0, &bytes);
    TOKEN_USER *user = (TOKEN_USER *)HeapAlloc(GetProcessHeap(), HEAP_ZERO_MEMORY, bytes);
    if (user == NULL) goto done;
    if (!GetTokenInformation(token, TokenUser, user, bytes, &bytes)
        || !ConvertSidToStringSidW(user->User.Sid, &owner)) goto allocated;
    if (app != NULL && !ConvertSidToStringSidW(app, &container)) goto allocated;
    wchar_t text[2048];
    int length = app == NULL
        ? swprintf(text, 2048, L"D:P(A;;GA;;;SY)(A;;GA;;;%ls)(A;;RC;;;OW)", owner)
        : swprintf(text, 2048, L"D:P(A;;GA;;;SY)(A;;GA;;;%ls)(A;;RC;;;OW)(A;;GRGX;;;%ls)", owner, container);
    if (length <= 0) goto allocated;
    valid = ConvertStringSecurityDescriptorToSecurityDescriptorW(text, SDDL_REVISION_1, result, NULL);
allocated:
    if (owner != NULL) LocalFree(owner);
    if (container != NULL) LocalFree(container);
    HeapFree(GetProcessHeap(), 0, user);
done:
    CloseHandle(token);
    return valid;
}

static BOOL protect_tree(const wchar_t *path, PACL acl, unsigned int depth, unsigned int *entries) {
    if (depth > 32 || ++*entries > 32768) return FALSE;
    DWORD attributes = GetFileAttributesW(path);
    if (attributes == INVALID_FILE_ATTRIBUTES || (attributes & FILE_ATTRIBUTE_REPARSE_POINT)) return FALSE;
    if (SetNamedSecurityInfoW((LPWSTR)path, SE_FILE_OBJECT,
            DACL_SECURITY_INFORMATION | PROTECTED_DACL_SECURITY_INFORMATION, NULL, NULL, acl, NULL) != ERROR_SUCCESS) return FALSE;
    if (!(attributes & FILE_ATTRIBUTE_DIRECTORY)) return TRUE;
    wchar_t *child = HeapAlloc(GetProcessHeap(), 0, 32768 * sizeof(wchar_t));
    if (child == NULL) return FALSE;
    if (swprintf(child, 32768, L"%ls\\*", path) <= 0) { HeapFree(GetProcessHeap(), 0, child); return FALSE; }
    WIN32_FIND_DATAW data;
    HANDLE search = FindFirstFileW(child, &data);
    if (search == INVALID_HANDLE_VALUE) {
        BOOL empty = GetLastError() == ERROR_FILE_NOT_FOUND;
        HeapFree(GetProcessHeap(), 0, child); return empty;
    }
    BOOL valid = TRUE;
    do {
        if (wcscmp(data.cFileName, L".") == 0 || wcscmp(data.cFileName, L"..") == 0) continue;
        if (swprintf(child, 32768, L"%ls\\%ls", path, data.cFileName) <= 0
            || !protect_tree(child, acl, depth + 1, entries)) { valid = FALSE; break; }
    } while (FindNextFileW(search, &data));
    if (valid && GetLastError() != ERROR_NO_MORE_FILES) valid = FALSE;
    FindClose(search);
    HeapFree(GetProcessHeap(), 0, child);
    return valid;
}

static BOOL configure_job(HANDLE job) {
    JOBOBJECT_EXTENDED_LIMIT_INFORMATION limits = {0};
    limits.BasicLimitInformation.LimitFlags = SANDBOX_FLAGS;
    limits.BasicLimitInformation.ActiveProcessLimit = 1;
    limits.BasicLimitInformation.PriorityClass = IDLE_PRIORITY_CLASS;
    limits.ProcessMemoryLimit = SANDBOX_MEMORY;
    limits.JobMemoryLimit = SANDBOX_MEMORY;
    JOBOBJECT_CPU_RATE_CONTROL_INFORMATION cpu = {0};
    cpu.ControlFlags = JOB_OBJECT_CPU_RATE_CONTROL_ENABLE | JOB_OBJECT_CPU_RATE_CONTROL_HARD_CAP;
    DWORD processors = GetActiveProcessorCount(ALL_PROCESSOR_GROUPS);
    DWORD_PTR affinity = 0, systemAffinity = 0;
    if (processors == 0 || processors > 2000 || !GetProcessAffinityMask(GetCurrentProcess(), &affinity, &systemAffinity)
        || affinity == 0) return FALSE;
    limits.BasicLimitInformation.Affinity = affinity & (~affinity + 1);
    cpu.CpuRate = 2000 / processors;
    JOBOBJECT_BASIC_UI_RESTRICTIONS ui = {0}; ui.UIRestrictionsClass = 0xFF;
    return SetInformationJobObject(job, JobObjectExtendedLimitInformation, &limits, sizeof(limits))
        && SetInformationJobObject(job, JobObjectCpuRateControlInformation, &cpu, sizeof(cpu))
        && SetInformationJobObject(job, JobObjectBasicUIRestrictions, &ui, sizeof(ui)) && sandbox_job(job);
}

static BOOL remove_profile(const wchar_t *moniker) {
    HRESULT status = DeleteAppContainerProfile(moniker);
    return SUCCEEDED(status) || status == HRESULT_FROM_WIN32(ERROR_FILE_NOT_FOUND)
        || status == HRESULT_FROM_WIN32(ERROR_NOT_FOUND);
}

static BOOL drain_job(HANDLE job) {
    if (!TerminateJobObject(job, 1)) return FALSE;
    for (unsigned int i = 0; i < 500; i++) {
        JOBOBJECT_BASIC_ACCOUNTING_INFORMATION state = {0};
        if (!QueryInformationJobObject(job, JobObjectBasicAccountingInformation, &state, sizeof(state), NULL)) return FALSE;
        if (state.ActiveProcesses == 0) return TRUE;
        Sleep(10);
    }
    return FALSE;
}

static BOOL threads_within_budget(DWORD pid) {
    HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
    if (snapshot == INVALID_HANDLE_VALUE) return FALSE;
    THREADENTRY32 thread = {0}; thread.dwSize = sizeof(thread);
    unsigned int count = 0;
    BOOL found = Thread32First(snapshot, &thread);
    while (found) {
        if (thread.th32OwnerProcessID == pid && ++count > 64) break;
        found = Thread32Next(snapshot, &thread);
    }
    BOOL valid = count <= 64 && (!found ? GetLastError() == ERROR_NO_MORE_FILES : FALSE);
    CloseHandle(snapshot);
    return valid;
}


/* Trust is established by administrator-owned paths, never by the current user's preferences. */
static BOOL administrator_sid(PSID sid) {
    if (IsWellKnownSid(sid, WinLocalSystemSid) || IsWellKnownSid(sid, WinBuiltinAdministratorsSid)) return TRUE;
    LPWSTR text = NULL;
    if (!ConvertSidToStringSidW(sid, &text)) return FALSE;
    BOOL trusted = wcscmp(text, L"S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464") == 0;
    LocalFree(text); return trusted; /* Windows Modules Installer / TrustedInstaller */
}

static BOOL protected_policy_path(const wchar_t *path, BOOL directory) {
    DWORD attributes = GetFileAttributesW(path);
    if (attributes == INVALID_FILE_ATTRIBUTES || (attributes & FILE_ATTRIBUTE_REPARSE_POINT)
        || !!(attributes & FILE_ATTRIBUTE_DIRECTORY) != !!directory) return FALSE;
    PSID owner = NULL; PACL acl = NULL; PSECURITY_DESCRIPTOR security = NULL;
    if (GetNamedSecurityInfoW((LPWSTR)path, SE_FILE_OBJECT, OWNER_SECURITY_INFORMATION | DACL_SECURITY_INFORMATION,
            &owner, NULL, &acl, NULL, &security) != ERROR_SUCCESS) return FALSE;
    BOOL valid = owner != NULL && administrator_sid(owner) && acl != NULL;
    for (DWORD i = 0; valid && i < acl->AceCount; i++) {
        void *raw = NULL;
        if (!GetAce(acl, i, &raw)) { valid = FALSE; break; }
        ACE_HEADER *header = (ACE_HEADER *)raw;
        if (header->AceFlags & INHERIT_ONLY_ACE) continue;
        if (header->AceType == ACCESS_DENIED_ACE_TYPE) continue;
        if (header->AceType != ACCESS_ALLOWED_ACE_TYPE) { valid = FALSE; break; }
        ACCESS_ALLOWED_ACE *ace = (ACCESS_ALLOWED_ACE *)raw;
        DWORD dangerous = WRITE_DAC | WRITE_OWNER | DELETE | GENERIC_ALL | GENERIC_WRITE;
        dangerous |= directory ? FILE_DELETE_CHILD : FILE_WRITE_DATA | FILE_APPEND_DATA | FILE_WRITE_ATTRIBUTES | FILE_WRITE_EA;
        if ((ace->Mask & dangerous) && !administrator_sid((PSID)&ace->SidStart)) valid = FALSE;
    }
    LocalFree(security); return valid;
}

static int read_policy(const wchar_t *path) {
    size_t length = wcslen(path);
    if (length < 4 || length >= 32768 || path[1] != L':' || path[2] != L'\\'
        || !((path[0] >= L'A' && path[0] <= L'Z') || (path[0] >= L'a' && path[0] <= L'z'))) return 2;
    for (size_t i = 3; i < length; i++) if (path[i] == L':' || path[i] == L'/' || path[i] < 32) return 2;
    wchar_t canonical[32768];
    DWORD size = GetFullPathNameW(path, 32768, canonical, NULL);
    if (size == 0 || size >= 32768 || _wcsicmp(canonical, path) != 0) return 2;
    for (size_t i = 3; i < length; i++) {
        if (canonical[i] != L'\\') continue;
        canonical[i] = 0;
        BOOL valid = protected_policy_path(canonical, TRUE);
        canonical[i] = L'\\';
        if (!valid) return 3;
    }
    wchar_t root[4] = {path[0], L':', L'\\', 0};
    if (!protected_policy_path(root, TRUE) || !protected_policy_path(canonical, FALSE)) return 3;
    HANDLE file = CreateFileW(canonical, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING,
            FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_SEQUENTIAL_SCAN, NULL);
    if (file == INVALID_HANDLE_VALUE) return 3;
    unsigned char bytes[65537]; DWORD count = 0, written = 0;
    BOOL valid = ReadFile(file, bytes, sizeof(bytes), &count, NULL) && count > 0 && count <= 65536;
    CloseHandle(file);
    if (!valid || !WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), bytes, count, &written, NULL) || written != count) return 3;
    return 0;
}

static int probe_jvm(const wchar_t *stage) {
    wchar_t file[32768];
    const wchar_t *modules[] = {L"vcruntime140.dll", L"vcruntime140_1.dll", L"msvcp140.dll",
        L"version.dll", L"winmm.dll", L"psapi.dll", L"dbghelp.dll", L"advapi32.dll",
        L"ws2_32.dll", L"ucrtbase.dll", L"user32.dll", L"powrprof.dll", L"umpdc.dll",
        L"api-ms-win-crt-string-l1-1-0.dll", L"api-ms-win-crt-stdio-l1-1-0.dll",
        L"api-ms-win-crt-math-l1-1-0.dll", L"api-ms-win-crt-runtime-l1-1-0.dll",
        L"api-ms-win-crt-utility-l1-1-0.dll", L"api-ms-win-crt-convert-l1-1-0.dll",
        L"api-ms-win-crt-environment-l1-1-0.dll", L"api-ms-win-crt-filesystem-l1-1-0.dll",
        L"api-ms-win-crt-heap-l1-1-0.dll", L"api-ms-win-crt-time-l1-1-0.dll"};
    for (size_t i = 0; i < sizeof(modules) / sizeof(modules[0]); ++i) {
        HMODULE module = LoadLibraryW(modules[i]);
        fwprintf(stderr, L"Sandbox DLL %ls win32=%lu\n", modules[i], module ? 0UL : GetLastError());
    }
    if (swprintf(file, 32768, L"%ls\\jre\\bin\\server\\jvm.dll", stage) <= 0) return 2;
    HANDLE image = CreateFileW(file, GENERIC_READ | GENERIC_EXECUTE, FILE_SHARE_READ,
        NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
    fwprintf(stderr, L"Sandbox JVM file win32=%lu\n", image != INVALID_HANDLE_VALUE ? 0UL : GetLastError());
    if (image != INVALID_HANDLE_VALUE) {
        HANDLE mapping = CreateFileMappingW(image, NULL, PAGE_EXECUTE_READ | SEC_IMAGE, 0, 0, NULL);
        fwprintf(stderr, L"Sandbox JVM mapping win32=%lu\n", mapping ? 0UL : GetLastError());
        if (mapping) CloseHandle(mapping);
        CloseHandle(image);
    }
    HMODULE unresolved = LoadLibraryExW(file, NULL, DONT_RESOLVE_DLL_REFERENCES);
    fwprintf(stderr, L"Sandbox JVM no imports win32=%lu\n", unresolved ? 0UL : GetLastError());
    if (unresolved) FreeLibrary(unresolved);
    HMODULE jvm = LoadLibraryW(file);
    fwprintf(stderr, L"Sandbox JVM image win32=%lu\n", jvm ? 0UL : GetLastError());
    if (!jvm) {
        jvm = LoadLibraryExW(file, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
        fwprintf(stderr, L"Sandbox JVM altered search win32=%lu\n", jvm ? 0UL : GetLastError());
    }
    if (!jvm) {
        jvm = LoadLibraryExW(file, NULL, LOAD_LIBRARY_SEARCH_SYSTEM32 | LOAD_LIBRARY_SEARCH_APPLICATION_DIR
            | LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR);
        fwprintf(stderr, L"Sandbox JVM default search win32=%lu\n", jvm ? 0UL : GetLastError());
    }
    if (!jvm) {
        wchar_t alias[32768];
        if (swprintf(alias, 32768, L"%ls\\jre\\bin\\mardexas-jvm-probe.dll", stage) > 0) {
            jvm = LoadLibraryW(alias);
            fwprintf(stderr, L"Sandbox JVM adjacent alias win32=%lu\n", jvm ? 0UL : GetLastError());
        }
    }
    PROCESS_MITIGATION_BINARY_SIGNATURE_POLICY signaturePolicy = {0};
    PROCESS_MITIGATION_IMAGE_LOAD_POLICY imagePolicy = {0};
    PROCESS_MITIGATION_DYNAMIC_CODE_POLICY codePolicy = {0};
    if (GetProcessMitigationPolicy(GetCurrentProcess(), ProcessSignaturePolicy, &signaturePolicy, sizeof(signaturePolicy))
        && GetProcessMitigationPolicy(GetCurrentProcess(), ProcessImageLoadPolicy, &imagePolicy, sizeof(imagePolicy))
        && GetProcessMitigationPolicy(GetCurrentProcess(), ProcessDynamicCodePolicy, &codePolicy, sizeof(codePolicy))) {
        fwprintf(stderr, L"Sandbox process signature=%lu image=%lu dynamic=%lu\n",
            signaturePolicy.Flags, imagePolicy.Flags, codePolicy.Flags);
    }
    if (!jvm) {
        typedef struct { USHORT length, maximum; PWSTR text; } NativeString;
        typedef LONG (NTAPI *NativeLoad)(PWSTR, ULONG *, NativeString *, PHANDLE);
        NativeLoad load = (NativeLoad)GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "LdrLoadDll");
        size_t bytes = wcslen(file) * sizeof(wchar_t);
        if (load && bytes < 65530) {
            NativeString name = {(USHORT)bytes, (USHORT)(bytes + sizeof(wchar_t)), file};
            HANDLE module = NULL;
            LONG status = load(NULL, NULL, &name, &module);
            fwprintf(stderr, L"Sandbox JVM native loader NTSTATUS=0x%08lx\n", (unsigned long)status);
        }
    }
    return jvm ? 0 : 1;
}

int wmain(int argc, wchar_t **argv) {
    if (argc == 3 && wcscmp(argv[1], L"--probe-jvm") == 0) return probe_jvm(argv[2]);
    if (argc != 3 && argc != 6) return 2;
    if (argc == 3 && wcscmp(argv[1], L"--policy") == 0) return read_policy(argv[2]);
    wchar_t name[128];
    if (!job_name(argv[2], name, 128)) return 2;
    if (argc == 3 && wcscmp(argv[1], L"--stop") == 0) {
        HANDLE job = OpenJobObjectW(JOB_OBJECT_TERMINATE | JOB_OBJECT_QUERY, FALSE, name);
        if (job == NULL) {
            return GetLastError() == ERROR_FILE_NOT_FOUND && remove_profile(name + 6) ? 0 : 3;
        }
        BOOL stopped = drain_job(job);
        CloseHandle(job);
        return stopped && remove_profile(name + 6) ? 0 : 3;
    }
    if (argc != 6 || wcscmp(argv[1], L"--run") != 0) return 2;
    wchar_t *end = NULL;
    unsigned long parentId = wcstoul(argv[3], &end, 10);
    if (*end || parentId == 0) return 2;
    unsigned long entries = wcstoul(argv[4], &end, 10);
    if (*end || entries == 0 || entries > 16) return 2;
    for (const wchar_t *c = argv[5]; *c; c++) {
        if (!((*c >= L'a' && *c <= L'z') || (*c >= L'A' && *c <= L'Z')
            || (*c >= L'0' && *c <= L'9') || *c == L'.' || *c == L'_' || *c == L'$')) return 2;
    }
    int result = 3;
    unsigned int startupStage = 1;
    HANDLE parent = OpenProcess(SYNCHRONIZE, FALSE, parentId);
    HANDLE job = NULL;
    PROCESS_INFORMATION process = {0};
    PSECURITY_DESCRIPTOR jobSecurity = NULL, treeSecurity = NULL;
    PSID sid = NULL;
    BOOL profileCreated = FALSE;
    LPWSTR profileDirectory = NULL;
    STARTUPINFOEXW startup = {0}; startup.StartupInfo.cb = sizeof(startup);
    SIZE_T size = 0;
    if (parent == NULL || !descriptor(NULL, &jobSecurity)) goto done;
    startupStage = 2;
    SECURITY_ATTRIBUTES security = {sizeof(security), jobSecurity, FALSE};
    job = CreateJobObjectW(&security, name);
    if (job == NULL || GetLastError() == ERROR_ALREADY_EXISTS || !configure_job(job)) goto done;
    startupStage = 3;
    /* Windows requires a registered per-user profile. Each invocation gets its own SID. */
    HRESULT profileStatus = CreateAppContainerProfile(name + 6, L"Mardexas plugin", L"Temporary plugin sandbox", NULL, 0, &sid);
    if (FAILED(profileStatus)) { SetLastError(HRESULT_CODE(profileStatus)); goto done; }
    profileCreated = TRUE;
    if (!descriptor(sid, &treeSecurity)) goto done;
    PACL acl = NULL; BOOL present = FALSE, defaulted = FALSE;
    if (!GetSecurityDescriptorDacl(treeSecurity, &present, &acl, &defaulted) || !present || acl == NULL) goto done;
    startupStage = 4;
    unsigned int files = 0;
    LPWSTR sidText = NULL;
    if (!ConvertSidToStringSidW(sid, &sidText)) goto done;
    HRESULT folderStatus = GetAppContainerFolderPath(sidText, &profileDirectory);
    LocalFree(sidText);
    if (FAILED(folderStatus)) { SetLastError(HRESULT_CODE(folderStatus)); goto done; }
    wchar_t probePath[32768], supervisorPath[32768];
    DWORD pathLength = GetModuleFileNameW(NULL, supervisorPath, 32768);
    if (pathLength == 0 || pathLength >= 32768
        || swprintf(probePath, 32768, L"%ls\\jre\\bin\\mardexas-probe.exe", argv[2]) <= 0
        || !CopyFileW(supervisorPath, probePath, TRUE)) goto done;
    BOOL protectedProfile = protect_tree(profileDirectory, acl, 0, &files);
    if (!protectedProfile || !protect_tree(argv[2], acl, 0, &files)) goto done;
    startupStage = 5;
    InitializeProcThreadAttributeList(NULL, 3, 0, &size);
    startup.lpAttributeList = (LPPROC_THREAD_ATTRIBUTE_LIST)HeapAlloc(GetProcessHeap(), 0, size);
    if (startup.lpAttributeList == NULL || !InitializeProcThreadAttributeList(startup.lpAttributeList, 3, 0, &size)) goto done;
    wchar_t sourceJvm[32768], aliasJvm[32768];
    if (swprintf(sourceJvm, 32768, L"%ls\\jre\\bin\\server\\jvm.dll", argv[2]) <= 0
        || swprintf(aliasJvm, 32768, L"%ls\\jre\\bin\\mardexas-jvm-probe.dll", argv[2]) <= 0
        || !CopyFileW(sourceJvm, aliasJvm, TRUE)) goto done;
    startupStage = 6;
    SECURITY_CAPABILITIES capabilities = {0}; capabilities.AppContainerSid = sid;
    DWORD policy = PROCESS_CREATION_ALL_APPLICATION_PACKAGES_OPT_OUT;
    HANDLE handles[3] = {GetStdHandle(STD_INPUT_HANDLE), GetStdHandle(STD_OUTPUT_HANDLE), GetStdHandle(STD_ERROR_HANDLE)};
    for (int i = 0; i < 3; i++) if (!SetHandleInformation(handles[i], HANDLE_FLAG_INHERIT, HANDLE_FLAG_INHERIT)) goto done;
    if (!UpdateProcThreadAttribute(startup.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES,
            &capabilities, sizeof(capabilities), NULL, NULL)
        || !UpdateProcThreadAttribute(startup.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_ALL_APPLICATION_PACKAGES_POLICY,
            &policy, sizeof(policy), NULL, NULL)
        || !UpdateProcThreadAttribute(startup.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST,
            handles, sizeof(handles), NULL, NULL)) goto done;
    startup.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
    startup.StartupInfo.hStdInput = handles[0]; startup.StartupInfo.hStdOutput = handles[1]; startup.StartupInfo.hStdError = handles[2];
    startupStage = 7;
    wchar_t java[32768], command[32768], classpath[16384];
    if (swprintf(java, 32768, L"%ls\\jre\\bin\\java.exe", argv[2]) <= 0) goto done;
    classpath[0] = 0;
    for (unsigned long i = 0; i < entries; i++) {
        size_t used = wcslen(classpath);
        if (swprintf(classpath + used, 16384 - used, L"%ls%ls\\classpath-%lu", i ? L";" : L"", argv[2], i) <= 0) goto done;
    }
    if (swprintf(command, 32768, L"\"%ls\" -Xmx64m -Xss512k -XX:MaxMetaspaceSize=64m -XX:MaxDirectMemorySize=16m "
        L"-XX:ReservedCodeCacheSize=32m -XX:ActiveProcessorCount=1 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError "
        L"-XX:-UsePerfData -XX:+DisableAttachMechanism -Xlog:disable --enable-native-access=ALL-UNNAMED "
        L"-Dfile.encoding=UTF-8 -Djava.awt.headless=true \"-Djava.io.tmpdir=%ls\" \"-Dmardexas.runner.stage=%ls\" "
        L"-cp \"%ls\" de.richmarkdown.plugins.runtime.PluginRunner %ls", java, argv[2], argv[2], classpath, argv[5]) <= 0) goto done;
    wchar_t systemRoot[MAX_PATH];
    UINT rootLength = GetWindowsDirectoryW(systemRoot, MAX_PATH);
    if (rootLength == 0 || rootLength >= MAX_PATH) goto done;
    /* The environment is an alphabetically sorted, double-NUL-terminated block.
       Redirect per-user and scratch paths to this run's protected directories. */
    wchar_t environment[32768];
    int environmentLength = swprintf(environment, 32768,
        L"LOCALAPPDATA=%ls%lcPATH=%ls\\jre\\bin%lcSystemRoot=%ls%lcTEMP=%ls%lcTMP=%ls%lcUSERPROFILE=%ls%lc",
        profileDirectory, L'\0', argv[2], L'\0', systemRoot, L'\0',
        argv[2], L'\0', argv[2], L'\0', profileDirectory, L'\0');
    if (environmentLength <= 0) goto done;
    if (swprintf(java, 32768, L"%ls", probePath) <= 0
        || swprintf(command, 32768, L"\"%ls\" --probe-jvm \"%ls\"", probePath, argv[2]) <= 0) goto done;
    startupStage = 13;
    if (GetFileAttributesW(java) == INVALID_FILE_ATTRIBUTES) goto done;
    startupStage = 8;
    if (!CreateProcessW(java, command, NULL, NULL, TRUE,
            EXTENDED_STARTUPINFO_PRESENT | CREATE_SUSPENDED | CREATE_UNICODE_ENVIRONMENT | CREATE_NO_WINDOW,
            environment, argv[2], &startup.StartupInfo, &process)) goto done;
    startupStage = 9;
    if (!AssignProcessToJobObject(job, process.hProcess)) goto done;
    startupStage = 10;
    if (!sandbox_token(process.hProcess, sid)) goto done;
    startupStage = 11;
    if (!sandbox_job(job)) goto done;
    startupStage = 12;
    wchar_t ready[32768];
    if (swprintf(ready, 32768, L"%ls\\ready", argv[2]) <= 0) goto done;
    HANDLE marker = CreateFileW(ready, GENERIC_WRITE, FILE_SHARE_READ, NULL, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, NULL);
    if (marker == INVALID_HANDLE_VALUE) goto done;
    CloseHandle(marker);
    if (ResumeThread(process.hThread) == (DWORD)-1) goto done;
    startupStage = 0;
    HANDLE waits[2] = {parent, process.hProcess};
    ULONGLONG deadline = GetTickCount64() + 300000;
    for (;;) {
        DWORD wait = WaitForMultipleObjects(2, waits, FALSE, 100);
        if (wait == WAIT_OBJECT_0 + 1) { DWORD code = 3; if (GetExitCodeProcess(process.hProcess, &code)) result = (int)code; if (code != 0) fprintf(stderr, "Sandbox Java exit 0x%08lx\n", code); break; }
        if (wait != WAIT_TIMEOUT || GetTickCount64() >= deadline || !threads_within_budget(process.dwProcessId)) break;
    }
done:
    if (startupStage != 0) result = (int)((startupStage << 16) | (GetLastError() & 0xFFFF));
    if (process.hProcess != NULL) {
        /* Also terminate a suspended child when assignment failed: it is not yet a job member. */
        TerminateProcess(process.hProcess, 1);
        if (WaitForSingleObject(process.hProcess, 5000) != WAIT_OBJECT_0) result = 3;
        CloseHandle(process.hThread); CloseHandle(process.hProcess);
    }
    if (job != NULL) { if (!drain_job(job)) result = 3; CloseHandle(job); }
    if (startup.lpAttributeList != NULL) { DeleteProcThreadAttributeList(startup.lpAttributeList); HeapFree(GetProcessHeap(), 0, startup.lpAttributeList); }
    CoTaskMemFree(profileDirectory);
    if (profileCreated && !remove_profile(name + 6)) result = 3;
    if (sid != NULL) FreeSid(sid);
    if (jobSecurity != NULL) LocalFree(jobSecurity);
    if (treeSecurity != NULL) LocalFree(treeSecurity);
    if (parent != NULL) CloseHandle(parent);
    return result;
}
