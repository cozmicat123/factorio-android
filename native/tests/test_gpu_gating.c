#include "gpu_gating.h"

#include <assert.h>
#include <elf.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void write_u16(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xffu);
    p[1] = (uint8_t)((v >> 8) & 0xffu);
}

static void write_u32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xffu);
    p[1] = (uint8_t)((v >> 8) & 0xffu);
    p[2] = (uint8_t)((v >> 16) & 0xffu);
    p[3] = (uint8_t)((v >> 24) & 0xffu);
}

static void write_u64(uint8_t *p, uint64_t v) {
    write_u32(p, (uint32_t)(v & 0xffffffffu));
    write_u32(p + 4, (uint32_t)(v >> 32));
}

/* Build a minimal synthetic ELF64 shared library with 1 DT_NEEDED string for testing */
static size_t build_synthetic_elf(uint8_t *buf, size_t cap, uint16_t machine, const char *needed) {
    memset(buf, 0, cap);
    const size_t phoff = 64;
    const size_t dynoff = 256;
    const size_t stroff = 384;
    const size_t nlen = strlen(needed) + 1;
    const size_t total = stroff + nlen + 16;
    assert(total <= cap);

    memcpy(buf, ELFMAG, SELFMAG);
    buf[EI_CLASS] = ELFCLASS64;
    buf[EI_DATA] = ELFDATA2LSB;
    buf[EI_VERSION] = EV_CURRENT;
    write_u16(buf + 16, ET_DYN);
    write_u16(buf + 18, machine);
    write_u32(buf + 20, EV_CURRENT);
    write_u64(buf + 32, phoff);
    write_u16(buf + 52, 64);
    write_u16(buf + 54, 56);
    write_u16(buf + 56, 2); /* PT_LOAD + PT_DYNAMIC */

    uint8_t *p0 = buf + phoff;
    write_u32(p0 + 0, PT_LOAD);
    write_u32(p0 + 4, PF_R);
    write_u64(p0 + 8, 0);
    write_u64(p0 + 16, 0x1000);
    write_u64(p0 + 24, 0x1000);
    write_u64(p0 + 32, total);
    write_u64(p0 + 40, total);
    write_u64(p0 + 48, 0x1000);

    uint8_t *p1 = buf + phoff + 56;
    write_u32(p1 + 0, PT_DYNAMIC);
    write_u32(p1 + 4, PF_R);
    write_u64(p1 + 8, dynoff);
    write_u64(p1 + 16, 0x1000 + dynoff);
    write_u64(p1 + 24, 0x1000 + dynoff);
    write_u64(p1 + 32, 48);
    write_u64(p1 + 40, 48);
    write_u64(p1 + 48, 8);

    write_u64(buf + dynoff + 0, DT_STRTAB);
    write_u64(buf + dynoff + 8, 0x1000 + stroff);
    write_u64(buf + dynoff + 16, DT_NEEDED);
    write_u64(buf + dynoff + 24, 1);
    write_u64(buf + dynoff + 32, DT_NULL);
    write_u64(buf + dynoff + 40, 0);

    buf[stroff] = '\0';
    memcpy(buf + stroff + 1, needed, nlen);
    return total;
}

static void test_gpu_classification(void) {
    char name[128];
    fa_gpu_unwrap_angle_name("ANGLE ((Samsung Xclipse 940) on Vulkan 1.3.279)", name, sizeof(name));
    assert(strcmp(name, "Samsung Xclipse 940") == 0);
    assert(fa_gpu_classify_vendor("ANGLE ((Samsung Xclipse 940) on Vulkan 1.3.279)") == FA_GPU_XCLIPSE);

    fa_gpu_unwrap_angle_name(
        "ANGLE (Imagination Technologies, Vulkan 1.4.317 (PowerVR C-Series CXTP-48-1536 MC1 (0x70061042)), PowerVR)",
        name, sizeof(name));
    assert(strcmp(name, "PowerVR C-Series CXTP-48-1536 MC1") == 0);
    assert(fa_gpu_classify_vendor(name) == FA_GPU_POWERVR);

    assert(fa_gpu_classify_vendor("Adreno (TM) 750") == FA_GPU_ADRENO);
    assert(fa_gpu_classify_vendor("Mali-G615 MC6") == FA_GPU_MALI);
    assert(fa_gpu_classify_vendor("Immortalis-G720 MC12") == FA_GPU_MALI);

    fa_gpu_unwrap_angle_name("ANGLE ((Samsung Xclipse 920) on Vulkan 1.3.279)", name, sizeof(name));
    assert(strcmp(name, "Samsung Xclipse 920") == 0);
    assert(fa_gpu_classify_vendor("ANGLE ((Samsung Xclipse 920) on Vulkan 1.3.279)") == FA_GPU_XCLIPSE);
    fa_gpu_unwrap_angle_name(
        "ANGLE (ARM, Vulkan 1.3.247 (Mali-G615 MC6 (0xB8A31030)), Mali-G615 MC6-44.1.0)",
        name, sizeof(name));
    assert(strcmp(name, "Mali-G615 MC6") == 0);
    assert(fa_gpu_classify_vendor(name) == FA_GPU_MALI);
    fa_gpu_unwrap_angle_name(
        "ANGLE (Qualcomm, Vulkan 1.3.128 (Adreno (TM) 750 (0x43051401)), Qualcomm Technologies Inc. Adreno Vulkan Driver-512.762.43)",
        name, sizeof(name));
    assert(strcmp(name, "Adreno (TM) 750") == 0);
    assert(fa_gpu_classify_vendor(name) == FA_GPU_ADRENO);
    assert(fa_gpu_classify_vendor("AMD Radeon Graphics (RADV VANGOGHLITE)") == FA_GPU_XCLIPSE);
    assert(fa_gpu_classify_vendor("PanVK-G57 MC2") == FA_GPU_MALI);
    assert(strcmp(fa_gpu_vendor_name(FA_GPU_ADRENO), "Adreno") == 0);
    printf("PASS: test_gpu_classification\n");
}

static void test_driver_gating(void) {
    fa_device_caps_t adreno = { .vendor = FA_GPU_ADRENO, .sdk_int = 37 };
    fa_device_caps_t mali = { .vendor = FA_GPU_MALI, .sdk_int = 35 };
    fa_device_caps_t xclipse = { .vendor = FA_GPU_XCLIPSE, .sdk_int = 36 };

    /* Path traversal guard */
    assert(fa_path_is_safe_archive_entry("vulkan.adreno.so"));
    assert(fa_path_is_safe_archive_entry("lib/libvulkan_freedreno.so"));
    assert(!fa_path_is_safe_archive_entry("../evil.so"));
    assert(!fa_path_is_safe_archive_entry("/etc/passwd"));
    assert(!fa_path_is_safe_archive_entry("a\\b.so"));

    /* AdrenoTools .zip metadata & soname vendor matching */
    fa_driver_meta_t turnip = { .name = "Turnip v27.0.0", .library_name = "vulkan.adreno.so", .schema_version = 1, .min_api = 28 };
    fa_driver_meta_t panvk = { .name = "PanVK r8", .library_name = "libvulkan_panfrost.so", .schema_version = 1, .min_api = 29 };
    fa_driver_meta_t qcom886 = {
        .name = "886.6", .library_name = "vulkan.adr886.so",
        .schema_version = 1, .min_api = 33, .vendor = "Qualcomm",
    };
    fa_driver_meta_t radv = {
        .name = "RADV Xclipse (Mesa 27.0.0-devel-1fb017b)", .library_name = "vulkan.radeon.so",
        .schema_version = 1, .min_api = 34, .vendor = "Mesa",
    };
    fa_gpu_vendor_t dv = FA_GPU_UNKNOWN;

    assert(fa_driver_soname_vendor("vulkan.adr886.so") == FA_GPU_ADRENO);
    assert(fa_driver_soname_vendor("vulkan.ad891.so") == FA_GPU_ADRENO);
    assert(fa_driver_soname_vendor("vulkan.radeon.so") == FA_GPU_XCLIPSE);
    assert(fa_driver_validate_meta(&turnip, &adreno, &dv).status == FA_GATE_OK && dv == FA_GPU_ADRENO);
    assert(fa_driver_validate_meta(&turnip, &mali, &dv).status == FA_GATE_REJECT);
    assert(fa_driver_validate_meta(&qcom886, &adreno, &dv).status == FA_GATE_OK && dv == FA_GPU_ADRENO);
    assert(fa_driver_validate_meta(&qcom886, &mali, &dv).status == FA_GATE_REJECT);
    assert(fa_driver_validate_meta(&qcom886, &xclipse, &dv).status == FA_GATE_REJECT);
    assert(fa_driver_validate_meta(&panvk, &mali, &dv).status == FA_GATE_OK && dv == FA_GPU_MALI);
    assert(fa_driver_validate_meta(&panvk, &adreno, &dv).status == FA_GATE_REJECT);
    assert(fa_driver_validate_meta(&panvk, &xclipse, &dv).status == FA_GATE_REJECT);
    assert(fa_driver_validate_meta(&radv, &xclipse, &dv).status == FA_GATE_OK && dv == FA_GPU_XCLIPSE);
    assert(fa_driver_validate_meta(&radv, &adreno, &dv).status == FA_GATE_REJECT);
    assert(fa_driver_validate_meta(&radv, &mali, &dv).status == FA_GATE_REJECT);

    /* ELF validation: accept Android Bionic ARM64, reject glibc Linux & x86_64 */
    uint8_t elf[512];
    size_t n = build_synthetic_elf(elf, sizeof(elf), EM_AARCH64, "libc.so");
    assert(fa_driver_validate_elf_bytes(elf, n).status == FA_GATE_OK);
    n = build_synthetic_elf(elf, sizeof(elf), EM_AARCH64, "libc.so.6");
    assert(fa_driver_validate_elf_bytes(elf, n).status == FA_GATE_REJECT);
    n = build_synthetic_elf(elf, sizeof(elf), EM_X86_64, "libc.so");
    assert(fa_driver_validate_elf_bytes(elf, n).status == FA_GATE_REJECT);
    printf("PASS: test_driver_gating\n");
}

static void test_zink_vulkan_baseline_gating(void) {
    const uint32_t vk13 = (1u << 22) | (3u << 12);
    const uint32_t vk14 = (1u << 22) | (4u << 12);

    /* Stock OnePlus 12 Qualcomm 0762.43: Vulkan 1.3 without VK_KHR_maintenance5 */
    fa_zink_vk_caps_t stock_a750 = {
        .probed = true,
        .api_version = vk13,
        .has_maintenance1 = true,
        .has_maintenance5 = false,
        .has_create_renderpass2 = true,
        .has_dynamic_rendering = true,
        .has_descriptor_template = true,
        .has_timeline_semaphore = true,
        .has_null_descriptor = true,
        .device_name = "Adreno (TM) 750",
    };
    fa_gate_result_t r = fa_zink_check_vk_caps(&stock_a750);
    assert(r.status == FA_GATE_REJECT);
    assert(strstr(r.reason, "VK_KHR_maintenance5") != NULL);

    /* Turnip v27.0.0 / PanVK v27.0.0 / Qualcomm v886.6: full Mesa 26.3 baseline */
    fa_zink_vk_caps_t vk14_ok = {
        .probed = true,
        .api_version = vk14,
        .has_maintenance1 = true,
        .has_maintenance5 = true,
        .has_create_renderpass2 = true,
        .has_dynamic_rendering = true,
        .has_descriptor_template = true,
        .has_timeline_semaphore = true,
        .has_null_descriptor = true,
        .device_name = "Turnip Adreno (TM) 750",
    };
    assert(fa_zink_check_vk_caps(&vk14_ok).status == FA_GATE_OK);

    /* Missing robustness2.nullDescriptor -> rejected */
    fa_zink_vk_caps_t no_null = vk14_ok;
    no_null.has_null_descriptor = false;
    r = fa_zink_check_vk_caps(&no_null);
    assert(r.status == FA_GATE_REJECT);
    assert(strstr(r.reason, "robustness2.nullDescriptor") != NULL);

    /* Missing native timelineSemaphore -> rejected */
    fa_zink_vk_caps_t no_tl = vk14_ok;
    no_tl.has_timeline_semaphore = false;
    r = fa_zink_check_vk_caps(&no_tl);
    assert(r.status == FA_GATE_REJECT);
    assert(strstr(r.reason, "VK_KHR_timeline_semaphore") != NULL);
    printf("PASS: test_zink_vulkan_baseline_gating\n");
}

int main(void) {
    test_gpu_classification();
    test_driver_gating();
    test_zink_vulkan_baseline_gating();
    return 0;
}
