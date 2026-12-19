/*
 * Pure C17 GPU-vendor gating, AdrenoTools .zip/soname/ELF validation,
 * toggle-incompatibility matrix, and drivercheck/speedtest output parser.
 *
 * Adapted from verified upstream rules in:
 *   - JulioFerrero/pocket-foundry (Gpu.kt, DriverImport.kt, DriverCheck.kt, SpeedTest.kt)
 *   - MojoLauncher (DriverManager.java, GLESProvider.java, MesaRenderSpec.java)
 */
#ifndef _POSIX_C_SOURCE
#define _POSIX_C_SOURCE 200809L
#endif
#include "gpu_gating.h"

#include <ctype.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static void set_result(fa_gate_result_t *res, fa_gate_status_t st, const char *fmt, ...) {
    res->status = st;
    if (!fmt || !fmt[0]) {
        res->reason[0] = '\0';
        return;
    }
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(res->reason, sizeof(res->reason), fmt, ap);
    va_end(ap);
}

static bool contains_ci(const char *haystack, const char *needle) {
    if (!haystack || !needle || !needle[0]) return false;
    size_t nlen = strlen(needle);
    for (const char *p = haystack; *p; p++) {
        size_t i = 0;
        while (i < nlen && p[i] &&
               tolower((unsigned char)p[i]) == tolower((unsigned char)needle[i])) {
            i++;
        }
        if (i == nlen) return true;
    }
    return false;
}

static bool ends_with(const char *s, const char *suffix) {
    if (!s || !suffix) return false;
    size_t sl = strlen(s), xl = strlen(suffix);
    return sl >= xl && memcmp(s + sl - xl, suffix, xl) == 0;
}

void fa_gpu_unwrap_angle_name(const char *renderer, char *out, size_t out_sz) {
    if (!out || out_sz == 0) return;
    out[0] = '\0';
    if (!renderer || !renderer[0]) return;

    if (strncmp(renderer, "ANGLE (", 7) == 0) {
        /* Samsung: "ANGLE ((Samsung Xclipse 940) on Vulkan ..." */
        if (strncmp(renderer, "ANGLE ((", 8) == 0) {
            const char *start = renderer + 8;
            const char *end = strstr(start, ") on Vulkan");
            if (end && end > start) {
                size_t len = (size_t)(end - start);
                if (len >= out_sz) len = out_sz - 1;
                memcpy(out, start, len);
                out[len] = '\0';
                return;
            }
        }
        /* Generic ANGLE on Vulkan: "... Vulkan 1.4.317 (PowerVR ... (0x70061042)) ..." */
        const char *vk = strstr(renderer, "Vulkan ");
        if (vk) {
            const char *lp = strchr(vk, '(');
            const char *hex = lp ? strstr(lp + 1, " (0x") : NULL;
            if (lp && hex && hex > lp + 1) {
                size_t len = (size_t)(hex - (lp + 1));
                if (len >= out_sz) len = out_sz - 1;
                memcpy(out, lp + 1, len);
                out[len] = '\0';
                return;
            }
        }
    }
    snprintf(out, out_sz, "%s", renderer);
}

fa_gpu_vendor_t fa_gpu_classify_vendor(const char *renderer) {
    char clean[256];
    fa_gpu_unwrap_angle_name(renderer, clean, sizeof(clean));
    if (!clean[0]) return FA_GPU_UNKNOWN;

    if (contains_ci(clean, "adreno") || contains_ci(clean, "freedreno") ||
        contains_ci(clean, "turnip") || contains_ci(clean, "qualcomm")) {
        return FA_GPU_ADRENO;
    }
    if (contains_ci(clean, "mali") || contains_ci(clean, "immortalis") ||
        contains_ci(clean, "panvk") || contains_ci(clean, "panfrost")) {
        return FA_GPU_MALI;
    }
    if (contains_ci(clean, "xclipse") || contains_ci(clean, "radv") ||
        contains_ci(clean, "samsung")) {
        return FA_GPU_XCLIPSE;
    }
    if (contains_ci(clean, "powervr") || contains_ci(clean, "imagination") ||
        contains_ci(clean, "rogue") || contains_ci(clean, "bxm-") ||
        contains_ci(clean, "cxtp-")) {
        return FA_GPU_POWERVR;
    }
    return FA_GPU_UNKNOWN;
}

const char *fa_gpu_vendor_name(fa_gpu_vendor_t vendor) {
    switch (vendor) {
        case FA_GPU_ADRENO:  return "Adreno";
        case FA_GPU_MALI:    return "Mali";
        case FA_GPU_XCLIPSE: return "Xclipse";
        case FA_GPU_POWERVR: return "PowerVR";
        default:             return "Unknown";
    }
}

const char *fa_backend_name(fa_backend_t backend) {
    switch (backend) {
        case FA_BACKEND_ZINK_SYSTEM:    return "Zink (System Vulkan)";
        case FA_BACKEND_ZINK_CUSTOM:    return "Zink (Custom Vulkan Driver)";
        case FA_BACKEND_FREEDRENO_KGSL: return "Freedreno (Direct KGSL)";
        case FA_BACKEND_LTW_NATIVE:     return "LTW (Native OpenGL ES 3)";
        case FA_BACKEND_LTW_ANGLE:      return "LTW (ANGLE)";
        default:                        return "Unknown";
    }
}

static void append_csv(char *buf, size_t cap, size_t *pos, const char *item) {
    if (*pos + 1 >= cap) return;
    int wrote = snprintf(buf + *pos, cap - *pos, "%s%s", *pos ? ", " : "", item);
    if (wrote < 0) return;
    size_t adv = (size_t)wrote;
    *pos = (*pos + adv >= cap) ? (cap - 1) : (*pos + adv);
}

fa_gate_result_t fa_zink_check_vk_caps(const fa_zink_vk_caps_t *vk,
                                       bool allow_timeline_layer) {
    fa_gate_result_t res;
    set_result(&res, FA_GATE_OK, "");
    if (!vk || !vk->probed) {
        set_result(&res, FA_GATE_REJECT, "Vulkan physical device capabilities were not probed");
        return res;
    }
    const uint32_t major = (vk->api_version >> 22) & 0x7fu;
    const uint32_t minor = (vk->api_version >> 12) & 0x3ffu;
    const uint32_t vk_1_1 = (1u << 22) | (1u << 12);
    if (vk->api_version < vk_1_1) {
        set_result(&res, FA_GATE_REJECT,
                   "Vulkan %u.%u is below Vulkan 1.1 required by Mesa 26.3 Zink",
                   major, minor);
        return res;
    }

    char missing[192];
    missing[0] = '\0';
    size_t mpos = 0;
    if (!vk->has_maintenance1) append_csv(missing, sizeof(missing), &mpos, "VK_KHR_maintenance1");
    if (!vk->has_maintenance5) append_csv(missing, sizeof(missing), &mpos, "VK_KHR_maintenance5");
    if (!vk->has_create_renderpass2) append_csv(missing, sizeof(missing), &mpos, "VK_KHR_create_renderpass2");
    if (!vk->has_dynamic_rendering) append_csv(missing, sizeof(missing), &mpos, "VK_KHR_dynamic_rendering");
    if (!vk->has_descriptor_template) append_csv(missing, sizeof(missing), &mpos, "VK_KHR_descriptor_update_template");
    if (!vk->has_null_descriptor) append_csv(missing, sizeof(missing), &mpos, "robustness2.nullDescriptor");
    if (!vk->has_timeline_semaphore && !allow_timeline_layer) {
        append_csv(missing, sizeof(missing), &mpos, "VK_KHR_timeline_semaphore");
    }

    if (missing[0] != '\0') {
        if (vk->device_name[0] != '\0') {
            set_result(&res, FA_GATE_REJECT,
                       "Vulkan %u.%u (%s) lacks %s required by Mesa 26.3 Zink; "
                       "use Freedreno KGSL, LTW, or a Vulkan 1.4 custom driver",
                       major, minor, vk->device_name, missing);
        } else {
            set_result(&res, FA_GATE_REJECT,
                       "Vulkan %u.%u lacks %s required by Mesa 26.3 Zink; "
                       "use Freedreno KGSL, LTW, or a Vulkan 1.4 custom driver",
                       major, minor, missing);
        }
        return res;
    }

    if (!vk->has_timeline_semaphore && allow_timeline_layer) {
        set_result(&res, FA_GATE_WARN,
                   "Vulkan %u.%u lacks native timelineSemaphore; "
                   "VK_LAYER_KHRONOS_timeline_semaphore required",
                   major, minor);
    }
    return res;
}

fa_gate_result_t fa_backend_check(fa_backend_t backend, const fa_device_caps_t *caps) {
    fa_gate_result_t res;
    set_result(&res, FA_GATE_OK, "");
    if (!caps) {
        set_result(&res, FA_GATE_REJECT, "missing device capabilities");
        return res;
    }
    switch (backend) {
        case FA_BACKEND_ZINK_SYSTEM:
            if (!caps->has_vulkan_11) {
                set_result(&res, FA_GATE_REJECT, "Zink requires Vulkan 1.1 or newer");
                return res;
            }
            if (caps->system_vulkan.probed) {
                return fa_zink_check_vk_caps(&caps->system_vulkan, true);
            }
            return res;
        case FA_BACKEND_ZINK_CUSTOM:
            if (!caps->has_vulkan_11) {
                set_result(&res, FA_GATE_REJECT, "Custom Vulkan drivers require Vulkan 1.1 support");
            } else if (caps->sdk_int < 28) {
                set_result(&res, FA_GATE_REJECT, "AdrenoTools custom drivers require Android 9 (API 28) or newer");
            }
            return res;
        case FA_BACKEND_FREEDRENO_KGSL:
            if (caps->vendor != FA_GPU_ADRENO) {
                set_result(&res, FA_GATE_REJECT,
                           "Freedreno KGSL is Adreno-only (detected GPU: %s)",
                           fa_gpu_vendor_name(caps->vendor));
            } else if (!caps->has_kgsl_node) {
                set_result(&res, FA_GATE_REJECT,
                           "/dev/kgsl-3d0 is not accessible on this device");
            }
            return res;
        case FA_BACKEND_LTW_NATIVE:
            if (!caps->has_gles_30) {
                set_result(&res, FA_GATE_REJECT, "LTW requires OpenGL ES 3.0 or newer");
            }
            return res;
        case FA_BACKEND_LTW_ANGLE:
            if (!caps->has_gles_30) {
                set_result(&res, FA_GATE_REJECT, "LTW requires OpenGL ES 3.0 or newer");
            } else if (!caps->has_angle) {
                set_result(&res, FA_GATE_REJECT,
                           "No system or external ANGLE library found on this device");
            }
            return res;
        default:
            set_result(&res, FA_GATE_REJECT, "unsupported rendering backend");
            return res;
    }
}

bool fa_path_is_safe_archive_entry(const char *entry_name) {
    if (!entry_name || !entry_name[0]) return false;
    if (entry_name[0] == '/' || entry_name[0] == '\\') return false;
    const char *p = entry_name;
    while (*p) {
        const char *seg_start = p;
        while (*p && *p != '/') {
            unsigned char ch = (unsigned char)*p;
            if (ch == '\\' || ch < 0x20u) return false;
            p++;
        }
        size_t seg_len = (size_t)(p - seg_start);
        if (seg_len == 2 && seg_start[0] == '.' && seg_start[1] == '.') {
            return false;
        }
        if (*p == '/') p++;
    }
    return true;
}

static bool is_abbreviated_adreno_soname(const char *soname) {
    if (contains_ci(soname, "vulkan.adr")) return true;
    size_t len = strlen(soname);
    for (size_t i = 0; i + 10 <= len; i++) {
        if (tolower((unsigned char)soname[i]) == 'v' &&
            tolower((unsigned char)soname[i + 1]) == 'u' &&
            tolower((unsigned char)soname[i + 2]) == 'l' &&
            tolower((unsigned char)soname[i + 3]) == 'k' &&
            tolower((unsigned char)soname[i + 4]) == 'a' &&
            tolower((unsigned char)soname[i + 5]) == 'n' &&
            soname[i + 6] == '.' &&
            tolower((unsigned char)soname[i + 7]) == 'a' &&
            tolower((unsigned char)soname[i + 8]) == 'd' &&
            isdigit((unsigned char)soname[i + 9])) {
            return true;
        }
    }
    return false;
}

fa_gpu_vendor_t fa_driver_soname_vendor(const char *soname) {
    if (!soname || !soname[0]) return FA_GPU_UNKNOWN;
    if (contains_ci(soname, "freedreno") || contains_ci(soname, "turnip") ||
        contains_ci(soname, "adreno") || contains_ci(soname, "qcom") ||
        is_abbreviated_adreno_soname(soname)) {
        return FA_GPU_ADRENO;
    }
    if (contains_ci(soname, "panfrost") || contains_ci(soname, "panvk") ||
        contains_ci(soname, "mali")) {
        return FA_GPU_MALI;
    }
    if (contains_ci(soname, "radeon") || contains_ci(soname, "radv") ||
        contains_ci(soname, "xclipse")) {
        return FA_GPU_XCLIPSE;
    }
    if (contains_ci(soname, "powervr") || contains_ci(soname, "pvr")) {
        return FA_GPU_POWERVR;
    }
    return FA_GPU_UNKNOWN;
}

fa_gate_result_t fa_driver_validate_meta(const fa_driver_meta_t *meta,
                                         const fa_device_caps_t *caps,
                                         fa_gpu_vendor_t *out_driver_vendor) {
    fa_gate_result_t res;
    set_result(&res, FA_GATE_OK, "");
    if (out_driver_vendor) *out_driver_vendor = FA_GPU_UNKNOWN;
    if (!meta || !caps) {
        set_result(&res, FA_GATE_REJECT, "missing driver metadata or device info");
        return res;
    }
    if (caps->sdk_int < 28) {
        set_result(&res, FA_GATE_REJECT, "Custom Vulkan drivers require Android 9 (API 28) or newer");
        return res;
    }
    if (meta->schema_version != 1) {
        set_result(&res, FA_GATE_REJECT,
                   "Unsupported AdrenoTools meta.json schemaVersion=%d (expected 1)",
                   meta->schema_version);
        return res;
    }
    if (!meta->library_name[0] || !fa_path_is_safe_archive_entry(meta->library_name) ||
        strchr(meta->library_name, '/') != NULL) {
        set_result(&res, FA_GATE_REJECT, "Invalid libraryName in meta.json");
        return res;
    }
    if (!ends_with(meta->library_name, ".so")) {
        set_result(&res, FA_GATE_REJECT, "Driver libraryName '%s' is not a .so library",
                   meta->library_name);
        return res;
    }
    if (meta->min_api > 0 && caps->sdk_int < meta->min_api) {
        set_result(&res, FA_GATE_REJECT,
                   "Driver requires Android API %d (device is API %d)",
                   meta->min_api, caps->sdk_int);
        return res;
    }

    fa_gpu_vendor_t drv_vendor = fa_driver_soname_vendor(meta->library_name);
    if (drv_vendor == FA_GPU_UNKNOWN && meta->name[0]) {
        drv_vendor = fa_gpu_classify_vendor(meta->name);
    }
    if (drv_vendor == FA_GPU_UNKNOWN && meta->vendor[0]) {
        drv_vendor = fa_gpu_classify_vendor(meta->vendor);
    }
    if (out_driver_vendor) *out_driver_vendor = drv_vendor;

    if (drv_vendor != FA_GPU_UNKNOWN && caps->vendor != FA_GPU_UNKNOWN &&
        drv_vendor != caps->vendor) {
        set_result(&res, FA_GATE_REJECT,
                   "Driver '%s' targets %s GPUs, but this device has %s",
                   meta->library_name, fa_gpu_vendor_name(drv_vendor),
                   fa_gpu_vendor_name(caps->vendor));
        return res;
    }
    if (drv_vendor == FA_GPU_UNKNOWN) {
        set_result(&res, FA_GATE_WARN,
                   "Unrecognized Vulkan driver soname '%s'; verify with driver self-check",
                   meta->library_name);
    }
    return res;
}

static uint16_t rd_u16_le(const uint8_t *p) {
    return (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

static uint32_t rd_u32_le(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) |
           ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static uint64_t rd_u64_le(const uint8_t *p) {
    return (uint64_t)rd_u32_le(p) | ((uint64_t)rd_u32_le(p + 4) << 32);
}

fa_gate_result_t fa_driver_validate_elf_bytes(const uint8_t *buf, size_t len) {
    fa_gate_result_t res;
    set_result(&res, FA_GATE_OK, "");
    if (!buf || len < sizeof(Elf64_Ehdr)) {
        set_result(&res, FA_GATE_REJECT, "Driver file is truncated or not an ELF binary");
        return res;
    }
    if (memcmp(buf, ELFMAG, SELFMAG) != 0 ||
        buf[EI_CLASS] != ELFCLASS64 ||
        buf[EI_DATA] != ELFDATA2LSB) {
        set_result(&res, FA_GATE_REJECT, "Driver is not a 64-bit little-endian ELF library");
        return res;
    }
    uint16_t e_type = rd_u16_le(buf + 16);
    uint16_t e_machine = rd_u16_le(buf + 18);
    if (e_machine != EM_AARCH64) {
        set_result(&res, FA_GATE_REJECT, "Driver is not an ARM64 (AArch64) library");
        return res;
    }
    if (e_type != ET_DYN) {
        set_result(&res, FA_GATE_REJECT, "Driver ELF is not a shared library (ET_DYN)");
        return res;
    }

    uint64_t phoff = rd_u64_le(buf + 32);
    uint16_t phentsize = rd_u16_le(buf + 54);
    uint16_t phnum = rd_u16_le(buf + 56);
    if (phentsize < sizeof(Elf64_Phdr) || phnum == 0 ||
        phoff > len || (uint64_t)phentsize * phnum > len - phoff) {
        set_result(&res, FA_GATE_REJECT, "Driver ELF program headers are out of bounds");
        return res;
    }

    uint64_t dyn_off = 0, dyn_sz = 0;
    bool has_dyn = false;
    for (uint16_t i = 0; i < phnum; i++) {
        const uint8_t *ph = buf + phoff + (size_t)i * phentsize;
        uint32_t p_type = rd_u32_le(ph + 0);
        if (p_type == PT_DYNAMIC) {
            dyn_off = rd_u64_le(ph + 8);
            dyn_sz = rd_u64_le(ph + 32);
            has_dyn = true;
            break;
        }
    }
    if (!has_dyn || dyn_off > len || dyn_sz > len - dyn_off) {
        set_result(&res, FA_GATE_REJECT, "Driver ELF lacks a valid PT_DYNAMIC segment");
        return res;
    }

    uint64_t strtab_va = 0;
    bool has_strtab = false;
    for (uint64_t off = 0; off + 16 <= dyn_sz; off += 16) {
        int64_t tag = (int64_t)rd_u64_le(buf + dyn_off + off);
        uint64_t val = rd_u64_le(buf + dyn_off + off + 8);
        if (tag == DT_NULL) break;
        if (tag == DT_STRTAB) {
            strtab_va = val;
            has_strtab = true;
        }
    }
    if (!has_strtab) {
        set_result(&res, FA_GATE_REJECT, "Driver ELF lacks DT_STRTAB");
        return res;
    }

    /* Translate DT_STRTAB virtual address to file offset via PT_LOAD */
    uint64_t strtab_off = 0;
    bool mapped = false;
    for (uint16_t i = 0; i < phnum; i++) {
        const uint8_t *ph = buf + phoff + (size_t)i * phentsize;
        uint32_t p_type = rd_u32_le(ph + 0);
        if (p_type != PT_LOAD) continue;
        uint64_t p_offset = rd_u64_le(ph + 8);
        uint64_t p_vaddr = rd_u64_le(ph + 16);
        uint64_t p_filesz = rd_u64_le(ph + 32);
        if (strtab_va >= p_vaddr && strtab_va < p_vaddr + p_filesz) {
            strtab_off = p_offset + (strtab_va - p_vaddr);
            mapped = (strtab_off < len);
            break;
        }
    }
    if (!mapped) {
        set_result(&res, FA_GATE_REJECT, "Driver ELF DT_STRTAB is not inside any PT_LOAD segment");
        return res;
    }

    for (uint64_t off = 0; off + 16 <= dyn_sz; off += 16) {
        int64_t tag = (int64_t)rd_u64_le(buf + dyn_off + off);
        uint64_t val = rd_u64_le(buf + dyn_off + off + 8);
        if (tag == DT_NULL) break;
        if (tag != DT_NEEDED) continue;
        if (val >= len - strtab_off) continue;
        const char *need = (const char *)(buf + strtab_off + val);
        size_t max_n = len - (size_t)(strtab_off + val);
        const void *nul = memchr(need, '\0', max_n);
        if (!nul) continue;
        if (strcmp(need, "libc.so.6") == 0 || strcmp(need, "ld-linux-aarch64.so.1") == 0) {
            set_result(&res, FA_GATE_REJECT,
                       "Driver links '%s' (glibc Linux build); Android Bionic AdrenoTools .zip required",
                       need);
            return res;
        }
    }
    return res;
}

fa_gate_result_t fa_driver_validate_elf_file(const char *path) {
    fa_gate_result_t res;
    if (!path || !path[0]) {
        set_result(&res, FA_GATE_REJECT, "empty driver library path");
        return res;
    }
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        set_result(&res, FA_GATE_REJECT, "cannot open driver library: %s", strerror(errno));
        return res;
    }
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        set_result(&res, FA_GATE_REJECT, "cannot stat driver library");
        return res;
    }
    /* Cap read at 64 MiB to protect memory on malformed files */
    if (st.st_size > (64LL << 20)) {
        close(fd);
        set_result(&res, FA_GATE_REJECT, "driver library exceeds 64 MiB sanity limit");
        return res;
    }
    size_t sz = (size_t)st.st_size;
    uint8_t *buf = (uint8_t *)malloc(sz);
    if (!buf) {
        close(fd);
        set_result(&res, FA_GATE_REJECT, "out of memory reading driver library");
        return res;
    }
    size_t got = 0;
    while (got < sz) {
        ssize_t r = read(fd, buf + got, sz - got);
        if (r <= 0) break;
        got += (size_t)r;
    }
    close(fd);
    if (got != sz) {
        free(buf);
        set_result(&res, FA_GATE_REJECT, "short read on driver library");
        return res;
    }
    res = fa_driver_validate_elf_bytes(buf, sz);
    free(buf);
    return res;
}

static void append_note(char *buf, size_t cap, size_t *pos, const char *msg) {
    if (*pos + 1 >= cap) return;
    int wrote = snprintf(buf + *pos, cap - *pos, "%s%s", *pos ? "; " : "", msg);
    if (wrote < 0) return;
    size_t adv = (size_t)wrote;
    *pos = (*pos + adv >= cap) ? (cap - 1) : (*pos + adv);
}

fa_gate_result_t fa_graphics_sanitize_config(fa_graphics_config_t *cfg,
                                             const fa_device_caps_t *caps) {
    fa_gate_result_t res;
    set_result(&res, FA_GATE_OK, "");
    if (!cfg || !caps) {
        set_result(&res, FA_GATE_REJECT, "missing graphics config or device info");
        return res;
    }

    fa_gate_result_t bcheck = fa_backend_check(cfg->backend, caps);
    if (bcheck.status == FA_GATE_REJECT) {
        return bcheck;
    }

    char notes[256];
    notes[0] = '\0';
    size_t npos = 0;
    bool warned = false;

    const bool is_zink = (cfg->backend == FA_BACKEND_ZINK_SYSTEM ||
                          cfg->backend == FA_BACKEND_ZINK_CUSTOM);
    const bool is_kgsl = (cfg->backend == FA_BACKEND_FREEDRENO_KGSL);
    const bool is_ltw = (cfg->backend == FA_BACKEND_LTW_NATIVE ||
                         cfg->backend == FA_BACKEND_LTW_ANGLE);

    if (cfg->backend == FA_BACKEND_ZINK_CUSTOM) {
        cfg->use_custom_vulkan = true;
        if (cfg->custom_driver_vendor != FA_GPU_UNKNOWN &&
            caps->vendor != FA_GPU_UNKNOWN &&
            cfg->custom_driver_vendor != caps->vendor) {
            set_result(&res, FA_GATE_REJECT,
                       "Selected custom Vulkan driver (%s) does not match device GPU (%s)",
                       fa_gpu_vendor_name(cfg->custom_driver_vendor),
                       fa_gpu_vendor_name(caps->vendor));
            return res;
        }
    } else if (cfg->use_custom_vulkan) {
        cfg->use_custom_vulkan = false;
        warned = true;
        append_note(notes, sizeof(notes), &npos,
                    "disabled custom Vulkan driver (only for Zink Custom)");
    }

    if (cfg->backend == FA_BACKEND_LTW_ANGLE) {
        cfg->use_angle = true;
    } else if (cfg->use_angle && !is_ltw) {
        cfg->use_angle = false;
        warned = true;
        append_note(notes, sizeof(notes), &npos, "disabled ANGLE (only applies to LTW)");
    }

    if (cfg->use_qgl_config &&
        !(cfg->backend == FA_BACKEND_ZINK_CUSTOM && caps->vendor == FA_GPU_ADRENO)) {
        cfg->use_qgl_config = false;
        warned = true;
        append_note(notes, sizeof(notes), &npos,
                    "disabled qgl_config.txt override (Adreno custom Vulkan only)");
    }

    if (cfg->use_timeline_layer && !is_zink) {
        cfg->use_timeline_layer = false;
        warned = true;
        append_note(notes, sizeof(notes), &npos,
                    "disabled Vulkan timeline layer (Zink only)");
    } else if (cfg->backend == FA_BACKEND_ZINK_SYSTEM &&
               caps->system_vulkan.probed &&
               !caps->system_vulkan.has_timeline_semaphore &&
               !cfg->use_timeline_layer) {
        cfg->use_timeline_layer = true;
        warned = true;
        append_note(notes, sizeof(notes), &npos,
                    "enabled Vulkan timeline layer (required by system Vulkan driver)");
    }

    if ((cfg->use_freedreno_sysmem || cfg->use_freedreno_ubwc_fix) && !is_kgsl) {
        cfg->use_freedreno_sysmem = false;
        cfg->use_freedreno_ubwc_fix = false;
        warned = true;
        append_note(notes, sizeof(notes), &npos,
                    "disabled Freedreno KGSL workarounds (Freedreno only)");
    }

    if (cfg->use_panvk_tiler_ir &&
        !(cfg->backend == FA_BACKEND_ZINK_CUSTOM && caps->vendor == FA_GPU_MALI)) {
        cfg->use_panvk_tiler_ir = false;
        warned = true;
        append_note(notes, sizeof(notes), &npos,
                    "disabled PanVK tiler IR (Mali PanVK only)");
    }

    /* ASTC 4x4 cache and Low-sprite halving are mutually exclusive (gl_layer.c:167) */
    if (cfg->use_astc_cache && cfg->use_low_sprites) {
        cfg->use_low_sprites = false;
        warned = true;
        append_note(notes, sizeof(notes), &npos,
                    "disabled Low-sprite halving (mutually exclusive with ASTC 4x4 cache)");
    }

    /* Low-sprite halving cannot share BC atlases with Factorio's GPU compressor (gl_layer.c:760) */
    if (cfg->use_low_sprites && cfg->use_gpu_compression) {
        cfg->use_gpu_compression = false;
        warned = true;
        append_note(notes, sizeof(notes), &npos,
                    "disabled GPU texture compression (incompatible with Low-sprite halving)");
    }

    if (warned) {
        set_result(&res, FA_GATE_WARN, "%s", notes);
    }
    return res;
}

bool fa_graphics_needs_gl_layer(const fa_graphics_config_t *cfg) {
    if (!cfg) return false;
    return cfg->use_astc_cache || cfg->use_low_sprites || cfg->clamp_gl_33;
}

/* Matches PocketFoundry DriverCheck.kt:62-67 cumulative extension-hiding ladder */
static const char *const k_hide_steps[] = {
    "",
    "VK_EXT_extended_dynamic_state3,VK_EXT_color_write_enable,VK_EXT_vertex_input_dynamic_state",
    "VK_EXT_extended_dynamic_state3,VK_EXT_color_write_enable,VK_EXT_vertex_input_dynamic_state,"
    "VK_EXT_extended_dynamic_state2",
    "VK_EXT_extended_dynamic_state3,VK_EXT_color_write_enable,VK_EXT_vertex_input_dynamic_state,"
    "VK_EXT_extended_dynamic_state2,VK_EXT_extended_dynamic_state",
};

size_t fa_drivercheck_hide_step_count(void) {
    return sizeof(k_hide_steps) / sizeof(k_hide_steps[0]);
}

const char *fa_drivercheck_hide_step(size_t step_index) {
    if (step_index >= fa_drivercheck_hide_step_count()) return NULL;
    return k_hide_steps[step_index];
}

void fa_drivercheck_parse_log(const char *log_text, fa_drivercheck_summary_t *out) {
    if (!out) return;
    memset(out, 0, sizeof(*out));
    out->memory_total_mb = -1;
    out->memory_avail_mb = -1;
    out->atlases.takes_mb = -1;
    if (!log_text) return;

    const char *line = log_text;
    while (*line) {
        const char *eol = strchr(line, '\n');
        size_t len = eol ? (size_t)(eol - line) : strlen(line);
        char buf[512];
        if (len >= sizeof(buf)) len = sizeof(buf) - 1;
        memcpy(buf, line, len);
        buf[len] = '\0';

        if (!out->has_fault &&
            (strstr(buf, "DEVICE LOST") || strstr(buf, "VK_ERROR_DEVICE_LOST") ||
             (strstr(buf, "JM atom ") && strstr(buf, " failed")))) {
            out->has_fault = true;
            snprintf(out->fault_line, sizeof(out->fault_line), "%s", buf);
        }
        if (strstr(buf, "KHR_timeline_semaphore is required")) {
            out->needs_timelines = true;
        }
        if (strstr(buf, "drivercheck: no OpenGL 3.3 context")) {
            out->needs_opengl33_override = true;
        }
        const char *zg = strstr(buf, "drivercheck: zink gated off: ");
        if (zg) {
            out->zink_gated_off = true;
            snprintf(out->zink_gate_reason, sizeof(out->zink_gate_reason), "%s", zg + 29);
        }

        int total_mb = 0, avail_mb = 0;
        if (sscanf(buf, "drivercheck: memory %d MB, %d MB available", &total_mb, &avail_mb) == 2) {
            out->memory_total_mb = total_mb;
            out->memory_avail_mb = avail_mb;
        }

        int draws = 0, back = 0, copies = 0, takes = 0, of_mb = 0;
        if (sscanf(buf, "drivercheck: atlases draws=%d comesBack=%d copies=%d takes=%d of=%d",
                   &draws, &back, &copies, &takes, &of_mb) == 5) {
            out->atlases.valid = true;
            out->atlases.draws = (draws == 1);
            out->atlases.comes_back = (back == 1);
            out->atlases.copies = (copies == 1);
            out->atlases.takes_mb = takes;
            out->atlases.compressed_mb = of_mb;
        }

        const char *fm = strstr(buf, "drivercheck: formats Vulkan ");
        if (fm) {
            char ver[16], bc[16], etc2[16], eac[16], astc[16];
            const char *colon = strstr(fm, "): BC ");
            if (colon && sscanf(fm + 28, "%15[^ ]", ver) == 1 &&
                sscanf(colon + 6, "%15[^,], ETC2 %15[^,], EAC %15[^,], ASTC %15s",
                       bc, etc2, eac, astc) == 4) {
                out->has_formats = true;
                snprintf(out->vulkan_version, sizeof(out->vulkan_version), "%s", ver);
                out->vk_bc = (strcmp(bc, "no") != 0);
                out->vk_etc2 = (strcmp(etc2, "no") != 0);
                out->vk_eac = (strcmp(eac, "no") != 0);
                out->vk_astc = (strcmp(astc, "no") != 0);
            }
        }

        int sw = 0, sh = 0, frames = 0;
        double ms = 0.0;
        if (out->speed_count < 8 &&
            sscanf(buf, "speedtest: %dx%d %d frames in %lf ms", &sw, &sh, &frames, &ms) == 4 &&
            frames > 0 && ms > 0.0) {
            fa_speed_sample_t *sp = &out->speed[out->speed_count++];
            sp->width = sw;
            sp->height = sh;
            sp->frames = frames;
            sp->elapsed_ms = ms;
            sp->ms_per_frame = ms / (double)frames;
        }

        line = eol ? (eol + 1) : (line + strlen(line));
    }
}
