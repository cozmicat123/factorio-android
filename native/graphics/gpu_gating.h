#ifndef FACTORIO_ANDROID_GPU_GATING_H
#define FACTORIO_ANDROID_GPU_GATING_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum fa_gpu_vendor {
    FA_GPU_UNKNOWN = 0,
    FA_GPU_ADRENO,
    FA_GPU_MALI,
    FA_GPU_XCLIPSE,
    FA_GPU_POWERVR,
} fa_gpu_vendor_t;

typedef enum fa_backend {
    FA_BACKEND_ZINK_SYSTEM = 0,
    FA_BACKEND_ZINK_CUSTOM,
    FA_BACKEND_FREEDRENO_KGSL,
    FA_BACKEND_LTW_NATIVE,
    FA_BACKEND_LTW_ANGLE,
} fa_backend_t;

/*
 * Vulkan physical-device capability snapshot for Mesa 26.3+ Zink gating.
 * Upstream Mesa 26.2.0+ (MR !41729, commits cac48876/41a3213d/8dd2f46b)
 * requires VK_KHR_maintenance5 in Zink's gl21_baseline alongside
 * maintenance1, create_renderpass2, dynamic_rendering, descriptor_update_template,
 * timelineSemaphore (unless VK_LAYER_KHRONOS_timeline_semaphore is enabled),
 * and robustness2.nullDescriptor.
 */
typedef struct fa_zink_vk_caps {
    bool probed;
    uint32_t api_version;         /* VkPhysicalDeviceProperties.apiVersion */
    bool has_maintenance1;        /* VK_KHR_maintenance1 */
    bool has_maintenance5;        /* VK_KHR_maintenance5 (+ maintenance5 feature) */
    bool has_create_renderpass2;  /* VK_KHR_create_renderpass2 */
    bool has_dynamic_rendering;   /* VK_KHR_dynamic_rendering (+ dynamicRendering feature) */
    bool has_descriptor_template; /* VK_KHR_descriptor_update_template */
    bool has_timeline_semaphore;  /* VK_KHR_timeline_semaphore or Vk1.2 timelineSemaphore */
    bool has_null_descriptor;     /* VK_EXT_robustness2 / VK_KHR_robustness2 nullDescriptor */
    char device_name[128];
} fa_zink_vk_caps_t;

typedef struct fa_device_caps {
    fa_gpu_vendor_t vendor;
    int sdk_int;
    bool has_vulkan_11;
    bool has_gles_30;
    bool has_kgsl_node;
    bool has_angle;
    fa_zink_vk_caps_t system_vulkan;
} fa_device_caps_t;

typedef struct fa_driver_meta {
    char name[128];
    char library_name[128];
    int schema_version;
    int min_api;
    char vendor[64];
} fa_driver_meta_t;

typedef struct fa_graphics_config {
    fa_backend_t backend;
    bool use_custom_vulkan;
    bool use_angle;
    bool use_qgl_config;
    bool use_timeline_layer;
    bool use_astc_cache;
    bool use_low_sprites;
    bool use_gpu_compression;
    bool use_freedreno_sysmem;
    bool use_freedreno_ubwc_fix;
    bool use_panvk_tiler_ir;
    bool clamp_gl_33;
    fa_gpu_vendor_t custom_driver_vendor;
} fa_graphics_config_t;

typedef enum fa_gate_status {
    FA_GATE_OK = 0,
    FA_GATE_WARN,
    FA_GATE_REJECT,
} fa_gate_status_t;

typedef struct fa_gate_result {
    fa_gate_status_t status;
    char reason[256];
} fa_gate_result_t;

typedef struct fa_atlas_check {
    bool valid;
    bool draws;
    bool comes_back;
    bool copies;
    int takes_mb;
    int compressed_mb;
} fa_atlas_check_t;

typedef struct fa_speed_sample {
    int width;
    int height;
    int frames;
    double elapsed_ms;
    double ms_per_frame;
} fa_speed_sample_t;

typedef struct fa_drivercheck_summary {
    bool has_fault;
    char fault_line[160];
    bool needs_timelines;
    bool needs_opengl33_override;
    bool zink_gated_off;
    char zink_gate_reason[256];
    int memory_total_mb;
    int memory_avail_mb;
    bool has_formats;
    char vulkan_version[16];
    bool vk_bc;
    bool vk_etc2;
    bool vk_eac;
    bool vk_astc;
    fa_atlas_check_t atlases;
    size_t speed_count;
    fa_speed_sample_t speed[8];
} fa_drivercheck_summary_t;

/* GPU renderer string unwrapping (ANGLE) & vendor classification */
void fa_gpu_unwrap_angle_name(const char *renderer, char *out, size_t out_sz);
fa_gpu_vendor_t fa_gpu_classify_vendor(const char *renderer);
const char *fa_gpu_vendor_name(fa_gpu_vendor_t vendor);
const char *fa_backend_name(fa_backend_t backend);

/* Mesa 26.3+ Zink Vulkan baseline check (for system or loaded custom Vulkan driver) */
fa_gate_result_t fa_zink_check_vk_caps(const fa_zink_vk_caps_t *vk,
                                       bool allow_timeline_layer);

/* Backend compatibility check (Mali is never blocked from Zink or ANGLE) */
fa_gate_result_t fa_backend_check(fa_backend_t backend, const fa_device_caps_t *caps);

/* AdrenoTools driver .zip path, meta.json, soname & ELF64 validation */
bool fa_path_is_safe_archive_entry(const char *entry_name);
fa_gpu_vendor_t fa_driver_soname_vendor(const char *soname);
fa_gate_result_t fa_driver_validate_meta(const fa_driver_meta_t *meta,
                                         const fa_device_caps_t *caps,
                                         fa_gpu_vendor_t *out_driver_vendor);
fa_gate_result_t fa_driver_validate_elf_bytes(const uint8_t *buf, size_t len);
fa_gate_result_t fa_driver_validate_elf_file(const char *path);

/* Toggle-incompatibility gating & deterministic sanitization */
fa_gate_result_t fa_graphics_sanitize_config(fa_graphics_config_t *cfg,
                                             const fa_device_caps_t *caps);
bool fa_graphics_needs_gl_layer(const fa_graphics_config_t *cfg);

/* Driver-check extension-hiding ladder & log/speedtest parsers */
size_t fa_drivercheck_hide_step_count(void);
const char *fa_drivercheck_hide_step(size_t step_index);
void fa_drivercheck_parse_log(const char *log_text, fa_drivercheck_summary_t *out);

#ifdef __cplusplus
}
#endif

#endif /* FACTORIO_ANDROID_GPU_GATING_H */
