/*
 * BroCU Zero-Root Hybrid Native Compute Engine (libbro_compute.so)
 * - 100% Android Bionic ARM64 ABI clean (only links libc.so + libdl.so; dlopens libvulkan.so)
 * - Zero root required, 100% Android 16 (targetSdk=36) 16KB-page & W^X compliant
 * - Pillar 1: Zero-PRoot Native Multi-Threaded ARM64 NEON CPU Compute + Syscall-Native FS Engine
 * - Pillar 2: Zero-Root Native Vulkan 1.3 GPU Compute (Tiled 16x16 FP32 GEMM + FP32 FMA Throughput)
 */

#include <stdint.h>
#include <stddef.h>
#include <stdarg.h>
#include <jni.h>
#include "spirv_shaders.h"

/* ---- Minimal Bionic libc / libdl declarations (no glibc headers/versions) ---- */
extern void *malloc(size_t size);
extern void *calloc(size_t nmemb, size_t size);
extern void free(void *ptr);
extern void *memcpy(void *dst, const void *src, size_t n);
extern void *memset(void *s, int c, size_t n);
extern int snprintf(char *str, size_t size, const char *format, ...);

typedef long bro_pthread_t;
extern int pthread_create(bro_pthread_t *thread, const void *attr, void *(*start_routine)(void *), void *arg);
extern int pthread_join(bro_pthread_t thread, void **retval);

#define RTLD_NOW   0x0002
#define RTLD_LOCAL 0x0000
extern void *dlopen(const char *filename, int flag);
extern void *dlsym(void *handle, const char *symbol);
extern int dlclose(void *handle);

/* ---- Raw AArch64 Linux kernel syscalls (100% ABI-identical on every Android ARM64 kernel) ---- */
#define SYS_openat        56
#define SYS_close         57
#define SYS_getdents64    61
#define SYS_read          63
#define SYS_newfstatat    79
#define SYS_clock_gettime 113

#define AT_FDCWD            (-100)
#define AT_SYMLINK_NOFOLLOW 0x100
#define O_RDONLY            0
#define O_NONBLOCK          0x800
#define O_DIRECTORY         0x4000
#define O_NOFOLLOW          0x10000
#define O_CLOEXEC           0x80000
#define CLOCK_MONOTONIC     1

struct k_timespec {
    int64_t tv_sec;
    int64_t tv_nsec;
};

/* Linux asm-generic/stat.h (AArch64 kernel ABI) */
struct k_stat {
    uint64_t st_dev;
    uint64_t st_ino;
    uint32_t st_mode;
    uint32_t st_nlink;
    uint32_t st_uid;
    uint32_t st_gid;
    uint64_t st_rdev;
    uint64_t __pad1;
    int64_t  st_size;
    int32_t  st_blksize;
    int32_t  __pad2;
    int64_t  st_blocks;
    int64_t  st_atime;
    int64_t  st_atime_nsec;
    int64_t  st_mtime;
    int64_t  st_mtime_nsec;
    int64_t  st_ctime;
    int64_t  st_ctime_nsec;
    uint32_t __unused4;
    uint32_t __unused5;
};

struct k_dirent64 {
    uint64_t d_ino;
    int64_t  d_off;
    uint16_t d_reclen;
    uint8_t  d_type;
    char     d_name[];
};

#define DT_UNKNOWN 0
#define DT_DIR     4
#define DT_REG     8
#define DT_LNK     10
#define S_IFMT     0170000
#define S_IFDIR    0040000
#define S_IFREG    0100000
#define S_IFLNK    0120000

static inline int64_t sys_call4(int64_t nr, int64_t a0, int64_t a1, int64_t a2, int64_t a3) {
    register int64_t x8 __asm__("x8") = nr;
    register int64_t x0 __asm__("x0") = a0;
    register int64_t x1 __asm__("x1") = a1;
    register int64_t x2 __asm__("x2") = a2;
    register int64_t x3 __asm__("x3") = a3;
    __asm__ volatile("svc #0"
                     : "+r"(x0)
                     : "r"(x8), "r"(x1), "r"(x2), "r"(x3)
                     : "memory", "cc");
    return x0;
}

static double now_ms(void) {
    struct k_timespec ts;
    sys_call4(SYS_clock_gettime, CLOCK_MONOTONIC, (int64_t)&ts, 0, 0);
    return (double)ts.tv_sec * 1000.0 + (double)ts.tv_nsec * 1e-6;
}

/* ---- Minimal Vulkan 1.0/1.3 C ABI Definitions (Khronos frozen 64-bit ABI) ---- */
typedef uint32_t VkFlags;
typedef uint32_t VkBool32;
typedef uint64_t VkDeviceSize;
typedef int32_t  VkResult;

typedef struct VkInstance_T *VkInstance;
typedef struct VkPhysicalDevice_T *VkPhysicalDevice;
typedef struct VkDevice_T *VkDevice;
typedef struct VkQueue_T *VkQueue;
typedef struct VkCommandBuffer_T *VkCommandBuffer;

typedef uint64_t VkDeviceMemory;
typedef uint64_t VkBuffer;
typedef uint64_t VkShaderModule;
typedef uint64_t VkPipelineLayout;
typedef uint64_t VkPipeline;
typedef uint64_t VkPipelineCache;
typedef uint64_t VkDescriptorSetLayout;
typedef uint64_t VkDescriptorPool;
typedef uint64_t VkDescriptorSet;
typedef uint64_t VkCommandPool;
typedef uint64_t VkFence;
typedef uint64_t VkSemaphore;

#define VK_SUCCESS 0
#define VK_WHOLE_SIZE (~0ULL)
#define VK_MAKE_VERSION(maj, min, pat) (((uint32_t)(maj) << 22) | ((uint32_t)(min) << 12) | (uint32_t)(pat))

#define VK_STRUCTURE_TYPE_APPLICATION_INFO                  0
#define VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO              1
#define VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO          2
#define VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO                3
#define VK_STRUCTURE_TYPE_SUBMIT_INFO                       4
#define VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO              5
#define VK_STRUCTURE_TYPE_FENCE_CREATE_INFO                 8
#define VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO                12
#define VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO         16
#define VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO 18
#define VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO      29
#define VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO       30
#define VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO 32
#define VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO       33
#define VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO      34
#define VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET              35
#define VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO          39
#define VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO      40
#define VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO         42

#define VK_QUEUE_COMPUTE_BIT              0x00000002
#define VK_BUFFER_USAGE_STORAGE_BUFFER_BIT 0x00000020
#define VK_SHARING_MODE_EXCLUSIVE         0
#define VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT  0x00000001
#define VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT  0x00000002
#define VK_MEMORY_PROPERTY_HOST_COHERENT_BIT 0x00000004
#define VK_MEMORY_HEAP_DEVICE_LOCAL_BIT      0x00000001
#define VK_SHADER_STAGE_COMPUTE_BIT          0x00000020
#define VK_DESCRIPTOR_TYPE_STORAGE_BUFFER    7
#define VK_PIPELINE_BIND_POINT_COMPUTE       1
#define VK_COMMAND_BUFFER_LEVEL_PRIMARY      0
#define VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT 0x00000001
#define VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT 0x00000002

typedef struct {
    uint32_t    sType;
    const void *pNext;
    const char *pApplicationName;
    uint32_t    applicationVersion;
    const char *pEngineName;
    uint32_t    engineVersion;
    uint32_t    apiVersion;
} VkApplicationInfo;

typedef struct {
    uint32_t                 sType;
    const void              *pNext;
    VkFlags                  flags;
    const VkApplicationInfo *pApplicationInfo;
    uint32_t                 enabledLayerCount;
    const char *const       *ppEnabledLayerNames;
    uint32_t                 enabledExtensionCount;
    const char *const       *ppEnabledExtensionNames;
} VkInstanceCreateInfo;

typedef struct {
    uint32_t     maxImageDimension1D;
    uint32_t     maxImageDimension2D;
    uint32_t     maxImageDimension3D;
    uint32_t     maxImageDimensionCube;
    uint32_t     maxImageArrayLayers;
    uint32_t     maxTexelBufferElements;
    uint32_t     maxUniformBufferRange;
    uint32_t     maxStorageBufferRange;
    uint32_t     maxPushConstantsSize;
    uint32_t     maxMemoryAllocationCount;
    uint32_t     maxSamplerAllocationCount;
    VkDeviceSize bufferImageGranularity;
    VkDeviceSize sparseAddressSpaceSize;
    uint32_t     maxBoundDescriptorSets;
    uint32_t     maxPerStageDescriptorSamplers;
    uint32_t     maxPerStageDescriptorUniformBuffers;
    uint32_t     maxPerStageDescriptorStorageBuffers;
    uint32_t     maxPerStageDescriptorSampledImages;
    uint32_t     maxPerStageDescriptorStorageImages;
    uint32_t     maxPerStageDescriptorInputAttachments;
    uint32_t     maxPerStageResources;
    uint32_t     maxDescriptorSetSamplers;
    uint32_t     maxDescriptorSetUniformBuffers;
    uint32_t     maxDescriptorSetUniformBuffersDynamic;
    uint32_t     maxDescriptorSetStorageBuffers;
    uint32_t     maxDescriptorSetStorageBuffersDynamic;
    uint32_t     maxDescriptorSetSampledImages;
    uint32_t     maxDescriptorSetStorageImages;
    uint32_t     maxDescriptorSetInputAttachments;
    uint32_t     maxVertexInputAttributes;
    uint32_t     maxVertexInputBindings;
    uint32_t     maxVertexInputAttributeOffset;
    uint32_t     maxVertexInputBindingStride;
    uint32_t     maxVertexOutputComponents;
    uint32_t     maxTessellationGenerationLevel;
    uint32_t     maxTessellationPatchSize;
    uint32_t     maxTessellationControlPerVertexInputComponents;
    uint32_t     maxTessellationControlPerVertexOutputComponents;
    uint32_t     maxTessellationControlPerPatchOutputComponents;
    uint32_t     maxTessellationControlTotalOutputComponents;
    uint32_t     maxTessellationEvaluationInputComponents;
    uint32_t     maxTessellationEvaluationOutputComponents;
    uint32_t     maxGeometryShaderInvocations;
    uint32_t     maxGeometryInputComponents;
    uint32_t     maxGeometryOutputComponents;
    uint32_t     maxGeometryOutputVertices;
    uint32_t     maxGeometryTotalOutputComponents;
    uint32_t     maxFragmentInputComponents;
    uint32_t     maxFragmentOutputAttachments;
    uint32_t     maxFragmentDualSrcAttachments;
    uint32_t     maxFragmentCombinedOutputResources;
    uint32_t     maxComputeSharedMemorySize;
    uint32_t     maxComputeWorkGroupCount[3];
    uint32_t     maxComputeWorkGroupInvocations;
    uint32_t     maxComputeWorkGroupSize[3];
    uint8_t      _pad_rest[1024];
} VkPhysicalDeviceLimitsPartial;

typedef struct {
    uint32_t                      apiVersion;
    uint32_t                      driverVersion;
    uint32_t                      vendorID;
    uint32_t                      deviceID;
    uint32_t                      deviceType;
    char                          deviceName[256];
    uint8_t                       pipelineCacheUUID[16];
    VkPhysicalDeviceLimitsPartial limits;
} VkPhysicalDevicePropertiesPartial;

typedef struct {
    VkFlags  queueFlags;
    uint32_t queueCount;
    uint32_t timestampValidBits;
    uint32_t minImageTransferGranularity[3];
} VkQueueFamilyProperties;

typedef struct {
    VkFlags  propertyFlags;
    uint32_t heapIndex;
} VkMemoryType;

typedef struct {
    VkDeviceSize size;
    VkFlags      flags;
} VkMemoryHeap;

typedef struct {
    uint32_t     memoryTypeCount;
    VkMemoryType memoryTypes[32];
    uint32_t     memoryHeapCount;
    VkMemoryHeap memoryHeaps[16];
} VkPhysicalDeviceMemoryProperties;

typedef struct {
    uint32_t     sType;
    const void  *pNext;
    VkFlags      flags;
    uint32_t     queueFamilyIndex;
    uint32_t     queueCount;
    const float *pQueuePriorities;
} VkDeviceQueueCreateInfo;

typedef struct {
    uint32_t                       sType;
    const void                    *pNext;
    VkFlags                        flags;
    uint32_t                       queueCreateInfoCount;
    const VkDeviceQueueCreateInfo *pQueueCreateInfos;
    uint32_t                       enabledLayerCount;
    const char *const             *ppEnabledLayerNames;
    uint32_t                       enabledExtensionCount;
    const char *const             *ppEnabledExtensionNames;
    const void                    *pEnabledFeatures;
} VkDeviceCreateInfo;

typedef struct {
    uint32_t        sType;
    const void     *pNext;
    VkFlags         flags;
    VkDeviceSize    size;
    VkFlags         usage;
    uint32_t        sharingMode;
    uint32_t        queueFamilyIndexCount;
    const uint32_t *pQueueFamilyIndices;
} VkBufferCreateInfo;

typedef struct {
    VkDeviceSize size;
    VkDeviceSize alignment;
    uint32_t     memoryTypeBits;
} VkMemoryRequirements;

typedef struct {
    uint32_t     sType;
    const void  *pNext;
    VkDeviceSize allocationSize;
    uint32_t     memoryTypeIndex;
} VkMemoryAllocateInfo;

typedef struct {
    uint32_t        sType;
    const void     *pNext;
    VkFlags         flags;
    size_t          codeSize;
    const uint32_t *pCode;
} VkShaderModuleCreateInfo;

typedef struct {
    uint32_t    binding;
    uint32_t    descriptorType;
    uint32_t    descriptorCount;
    VkFlags     stageFlags;
    const void *pImmutableSamplers;
} VkDescriptorSetLayoutBinding;

typedef struct {
    uint32_t                            sType;
    const void                         *pNext;
    VkFlags                             flags;
    uint32_t                            bindingCount;
    const VkDescriptorSetLayoutBinding *pBindings;
} VkDescriptorSetLayoutCreateInfo;

typedef struct {
    VkFlags  stageFlags;
    uint32_t offset;
    uint32_t size;
} VkPushConstantRange;

typedef struct {
    uint32_t                     sType;
    const void                  *pNext;
    VkFlags                      flags;
    uint32_t                     setLayoutCount;
    const VkDescriptorSetLayout *pSetLayouts;
    uint32_t                     pushConstantRangeCount;
    const VkPushConstantRange   *pPushConstantRanges;
} VkPipelineLayoutCreateInfo;

typedef struct {
    uint32_t       sType;
    const void    *pNext;
    VkFlags        flags;
    VkFlags        stage;
    VkShaderModule module;
    const char    *pName;
    const void    *pSpecializationInfo;
} VkPipelineShaderStageCreateInfo;

typedef struct {
    uint32_t                        sType;
    const void                     *pNext;
    VkFlags                         flags;
    VkPipelineShaderStageCreateInfo stage;
    VkPipelineLayout                layout;
    VkPipeline                      basePipelineHandle;
    int32_t                         basePipelineIndex;
} VkComputePipelineCreateInfo;

typedef struct {
    uint32_t type;
    uint32_t descriptorCount;
} VkDescriptorPoolSize;

typedef struct {
    uint32_t                    sType;
    const void                 *pNext;
    VkFlags                     flags;
    uint32_t                    maxSets;
    uint32_t                    poolSizeCount;
    const VkDescriptorPoolSize *pPoolSizes;
} VkDescriptorPoolCreateInfo;

typedef struct {
    uint32_t                     sType;
    const void                  *pNext;
    VkDescriptorPool             descriptorPool;
    uint32_t                     descriptorSetCount;
    const VkDescriptorSetLayout *pSetLayouts;
} VkDescriptorSetAllocateInfo;

typedef struct {
    VkBuffer     buffer;
    VkDeviceSize offset;
    VkDeviceSize range;
} VkDescriptorBufferInfo;

typedef struct {
    uint32_t                      sType;
    const void                   *pNext;
    VkDescriptorSet               dstSet;
    uint32_t                      dstBinding;
    uint32_t                      dstArrayElement;
    uint32_t                      descriptorCount;
    uint32_t                      descriptorType;
    const void                   *pImageInfo;
    const VkDescriptorBufferInfo *pBufferInfo;
    const void                   *pTexelBufferView;
} VkWriteDescriptorSet;

typedef struct {
    uint32_t    sType;
    const void *pNext;
    VkFlags     flags;
    uint32_t    queueFamilyIndex;
} VkCommandPoolCreateInfo;

typedef struct {
    uint32_t      sType;
    const void   *pNext;
    VkCommandPool commandPool;
    uint32_t      level;
    uint32_t      commandBufferCount;
} VkCommandBufferAllocateInfo;

typedef struct {
    uint32_t    sType;
    const void *pNext;
    VkFlags     flags;
    const void *pInheritanceInfo;
} VkCommandBufferBeginInfo;

typedef struct {
    uint32_t               sType;
    const void            *pNext;
    uint32_t               waitSemaphoreCount;
    const VkSemaphore     *pWaitSemaphores;
    const VkFlags         *pWaitDstStageMask;
    uint32_t               commandBufferCount;
    const VkCommandBuffer *pCommandBuffers;
    uint32_t               signalSemaphoreCount;
    const VkSemaphore     *pSignalSemaphores;
} VkSubmitInfo;

typedef struct {
    uint32_t    sType;
    const void *pNext;
    VkFlags     flags;
} VkFenceCreateInfo;

/* ---- Vulkan Function Pointer Table ---- */
typedef struct {
    void *lib;
    VkResult (*vkCreateInstance)(const VkInstanceCreateInfo *, const void *, VkInstance *);
    void     (*vkDestroyInstance)(VkInstance, const void *);
    VkResult (*vkEnumeratePhysicalDevices)(VkInstance, uint32_t *, VkPhysicalDevice *);
    void     (*vkGetPhysicalDeviceProperties)(VkPhysicalDevice, VkPhysicalDevicePropertiesPartial *);
    void     (*vkGetPhysicalDeviceQueueFamilyProperties)(VkPhysicalDevice, uint32_t *, VkQueueFamilyProperties *);
    void     (*vkGetPhysicalDeviceMemoryProperties)(VkPhysicalDevice, VkPhysicalDeviceMemoryProperties *);
    VkResult (*vkCreateDevice)(VkPhysicalDevice, const VkDeviceCreateInfo *, const void *, VkDevice *);
    void     (*vkDestroyDevice)(VkDevice, const void *);
    void     (*vkGetDeviceQueue)(VkDevice, uint32_t, uint32_t, VkQueue *);
    VkResult (*vkCreateBuffer)(VkDevice, const VkBufferCreateInfo *, const void *, VkBuffer *);
    void     (*vkDestroyBuffer)(VkDevice, VkBuffer, const void *);
    void     (*vkGetBufferMemoryRequirements)(VkDevice, VkBuffer, VkMemoryRequirements *);
    VkResult (*vkAllocateMemory)(VkDevice, const VkMemoryAllocateInfo *, const void *, VkDeviceMemory *);
    void     (*vkFreeMemory)(VkDevice, VkDeviceMemory, const void *);
    VkResult (*vkBindBufferMemory)(VkDevice, VkBuffer, VkDeviceMemory, VkDeviceSize);
    VkResult (*vkMapMemory)(VkDevice, VkDeviceMemory, VkDeviceSize, VkDeviceSize, VkFlags, void **);
    void     (*vkUnmapMemory)(VkDevice, VkDeviceMemory);
    VkResult (*vkCreateShaderModule)(VkDevice, const VkShaderModuleCreateInfo *, const void *, VkShaderModule *);
    void     (*vkDestroyShaderModule)(VkDevice, VkShaderModule, const void *);
    VkResult (*vkCreateDescriptorSetLayout)(VkDevice, const VkDescriptorSetLayoutCreateInfo *, const void *, VkDescriptorSetLayout *);
    void     (*vkDestroyDescriptorSetLayout)(VkDevice, VkDescriptorSetLayout, const void *);
    VkResult (*vkCreatePipelineLayout)(VkDevice, const VkPipelineLayoutCreateInfo *, const void *, VkPipelineLayout *);
    void     (*vkDestroyPipelineLayout)(VkDevice, VkPipelineLayout, const void *);
    VkResult (*vkCreateComputePipelines)(VkDevice, VkPipelineCache, uint32_t, const VkComputePipelineCreateInfo *, const void *, VkPipeline *);
    void     (*vkDestroyPipeline)(VkDevice, VkPipeline, const void *);
    VkResult (*vkCreateDescriptorPool)(VkDevice, const VkDescriptorPoolCreateInfo *, const void *, VkDescriptorPool *);
    void     (*vkDestroyDescriptorPool)(VkDevice, VkDescriptorPool, const void *);
    VkResult (*vkAllocateDescriptorSets)(VkDevice, const VkDescriptorSetAllocateInfo *, VkDescriptorSet *);
    void     (*vkUpdateDescriptorSets)(VkDevice, uint32_t, const VkWriteDescriptorSet *, uint32_t, const void *);
    VkResult (*vkCreateCommandPool)(VkDevice, const VkCommandPoolCreateInfo *, const void *, VkCommandPool *);
    void     (*vkDestroyCommandPool)(VkDevice, VkCommandPool, const void *);
    VkResult (*vkAllocateCommandBuffers)(VkDevice, const VkCommandBufferAllocateInfo *, VkCommandBuffer *);
    VkResult (*vkBeginCommandBuffer)(VkCommandBuffer, const VkCommandBufferBeginInfo *);
    VkResult (*vkEndCommandBuffer)(VkCommandBuffer);
    VkResult (*vkResetCommandBuffer)(VkCommandBuffer, VkFlags);
    void     (*vkCmdBindPipeline)(VkCommandBuffer, uint32_t, VkPipeline);
    void     (*vkCmdBindDescriptorSets)(VkCommandBuffer, uint32_t, VkPipelineLayout, uint32_t, uint32_t, const VkDescriptorSet *, uint32_t, const uint32_t *);
    void     (*vkCmdPushConstants)(VkCommandBuffer, VkPipelineLayout, VkFlags, uint32_t, uint32_t, const void *);
    void     (*vkCmdDispatch)(VkCommandBuffer, uint32_t, uint32_t, uint32_t);
    VkResult (*vkQueueSubmit)(VkQueue, uint32_t, const VkSubmitInfo *, VkFence);
    VkResult (*vkCreateFence)(VkDevice, const VkFenceCreateInfo *, const void *, VkFence *);
    void     (*vkDestroyFence)(VkDevice, VkFence, const void *);
    VkResult (*vkWaitForFences)(VkDevice, uint32_t, const VkFence *, VkBool32, uint64_t);
    VkResult (*vkResetFences)(VkDevice, uint32_t, const VkFence *);
} VkApi;

static VkApi g_vk;
static int g_vk_loaded = 0;

#define LOAD_VK_FN(name) do { \
    g_vk.name = dlsym(g_vk.lib, #name); \
    if (!g_vk.name) return 0; \
} while (0)

static int load_vulkan_api(void) {
    if (g_vk_loaded) return 1;
    g_vk.lib = dlopen("/system/lib64/libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!g_vk.lib) g_vk.lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!g_vk.lib) return 0;

    LOAD_VK_FN(vkCreateInstance);
    LOAD_VK_FN(vkDestroyInstance);
    LOAD_VK_FN(vkEnumeratePhysicalDevices);
    LOAD_VK_FN(vkGetPhysicalDeviceProperties);
    LOAD_VK_FN(vkGetPhysicalDeviceQueueFamilyProperties);
    LOAD_VK_FN(vkGetPhysicalDeviceMemoryProperties);
    LOAD_VK_FN(vkCreateDevice);
    LOAD_VK_FN(vkDestroyDevice);
    LOAD_VK_FN(vkGetDeviceQueue);
    LOAD_VK_FN(vkCreateBuffer);
    LOAD_VK_FN(vkDestroyBuffer);
    LOAD_VK_FN(vkGetBufferMemoryRequirements);
    LOAD_VK_FN(vkAllocateMemory);
    LOAD_VK_FN(vkFreeMemory);
    LOAD_VK_FN(vkBindBufferMemory);
    LOAD_VK_FN(vkMapMemory);
    LOAD_VK_FN(vkUnmapMemory);
    LOAD_VK_FN(vkCreateShaderModule);
    LOAD_VK_FN(vkDestroyShaderModule);
    LOAD_VK_FN(vkCreateDescriptorSetLayout);
    LOAD_VK_FN(vkDestroyDescriptorSetLayout);
    LOAD_VK_FN(vkCreatePipelineLayout);
    LOAD_VK_FN(vkDestroyPipelineLayout);
    LOAD_VK_FN(vkCreateComputePipelines);
    LOAD_VK_FN(vkDestroyPipeline);
    LOAD_VK_FN(vkCreateDescriptorPool);
    LOAD_VK_FN(vkDestroyDescriptorPool);
    LOAD_VK_FN(vkAllocateDescriptorSets);
    LOAD_VK_FN(vkUpdateDescriptorSets);
    LOAD_VK_FN(vkCreateCommandPool);
    LOAD_VK_FN(vkDestroyCommandPool);
    LOAD_VK_FN(vkAllocateCommandBuffers);
    LOAD_VK_FN(vkBeginCommandBuffer);
    LOAD_VK_FN(vkEndCommandBuffer);
    LOAD_VK_FN(vkResetCommandBuffer);
    LOAD_VK_FN(vkCmdBindPipeline);
    LOAD_VK_FN(vkCmdBindDescriptorSets);
    LOAD_VK_FN(vkCmdPushConstants);
    LOAD_VK_FN(vkCmdDispatch);
    LOAD_VK_FN(vkQueueSubmit);
    LOAD_VK_FN(vkCreateFence);
    LOAD_VK_FN(vkDestroyFence);
    LOAD_VK_FN(vkWaitForFences);
    LOAD_VK_FN(vkResetFences);

    g_vk_loaded = 1;
    return 1;
}

static const char *vendor_name(uint32_t vid) {
    switch (vid) {
        case 0x5143: return "Qualcomm";
        case 0x13B5: return "ARM";
        case 0x1010: return "Imagination";
        case 0x144D: return "Samsung";
        case 0x10DE: return "NVIDIA";
        case 0x1002: return "AMD";
        case 0x8086: return "Intel";
        default: return "Unknown";
    }
}

static const char *device_type_name(uint32_t dt) {
    switch (dt) {
        case 1: return "Integrated GPU";
        case 2: return "Discrete GPU";
        case 3: return "Virtual GPU";
        case 4: return "CPU";
        default: return "Other";
    }
}

static int find_mem_type(const VkPhysicalDeviceMemoryProperties *mp, uint32_t typeBits, VkFlags req) {
    for (uint32_t i = 0; i < mp->memoryTypeCount; i++) {
        if ((typeBits & (1u << i)) && ((mp->memoryTypes[i].propertyFlags & req) == req)) {
            return (int)i;
        }
    }
    return -1;
}

static int create_storage_buffer(
    VkDevice dev,
    const VkPhysicalDeviceMemoryProperties *mp,
    VkDeviceSize size,
    VkBuffer *outBuf,
    VkDeviceMemory *outMem
) {
    VkBufferCreateInfo bci;
    memset(&bci, 0, sizeof(bci));
    bci.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bci.size = size;
    bci.usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
    bci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;

    if (g_vk.vkCreateBuffer(dev, &bci, NULL, outBuf) != VK_SUCCESS) return 0;

    VkMemoryRequirements req;
    g_vk.vkGetBufferMemoryRequirements(dev, *outBuf, &req);

    /* Prefer unified DEVICE_LOCAL | HOST_VISIBLE | HOST_COHERENT (standard on mobile Adreno/Mali) */
    int memIdx = find_mem_type(mp, req.memoryTypeBits,
        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
    if (memIdx < 0) {
        memIdx = find_mem_type(mp, req.memoryTypeBits,
            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
    }
    if (memIdx < 0) {
        memIdx = find_mem_type(mp, req.memoryTypeBits, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT);
    }
    if (memIdx < 0) {
        g_vk.vkDestroyBuffer(dev, *outBuf, NULL);
        *outBuf = 0;
        return 0;
    }

    VkMemoryAllocateInfo mai;
    memset(&mai, 0, sizeof(mai));
    mai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    mai.allocationSize = req.size;
    mai.memoryTypeIndex = (uint32_t)memIdx;

    if (g_vk.vkAllocateMemory(dev, &mai, NULL, outMem) != VK_SUCCESS) {
        g_vk.vkDestroyBuffer(dev, *outBuf, NULL);
        *outBuf = 0;
        return 0;
    }
    if (g_vk.vkBindBufferMemory(dev, *outBuf, *outMem, 0) != VK_SUCCESS) {
        g_vk.vkFreeMemory(dev, *outMem, NULL);
        g_vk.vkDestroyBuffer(dev, *outBuf, NULL);
        *outMem = 0;
        *outBuf = 0;
        return 0;
    }
    return 1;
}

/* Helper: initialize temporary Vulkan instance + physical device + compute queue */
typedef struct {
    VkInstance inst;
    VkPhysicalDevice phys;
    VkDevice dev;
    VkQueue queue;
    uint32_t queueFamily;
    VkPhysicalDevicePropertiesPartial props;
    VkPhysicalDeviceMemoryProperties memProps;
} VkCtx;

static int vk_ctx_init(VkCtx *c, char *errBuf, size_t errCap) {
    memset(c, 0, sizeof(*c));
    if (!load_vulkan_api()) {
        snprintf(errBuf, errCap, "dlopen(libvulkan.so) failed");
        return 0;
    }

    VkApplicationInfo app;
    memset(&app, 0, sizeof(app));
    app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app.pApplicationName = "BroCU";
    app.applicationVersion = 1;
    app.pEngineName = "BroCompute";
    app.engineVersion = 1;
    app.apiVersion = VK_MAKE_VERSION(1, 1, 0);

    VkInstanceCreateInfo ici;
    memset(&ici, 0, sizeof(ici));
    ici.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ici.pApplicationInfo = &app;

    VkResult res = g_vk.vkCreateInstance(&ici, NULL, &c->inst);
    if (res != VK_SUCCESS) {
        app.apiVersion = VK_MAKE_VERSION(1, 0, 0);
        res = g_vk.vkCreateInstance(&ici, NULL, &c->inst);
    }
    if (res != VK_SUCCESS) {
        snprintf(errBuf, errCap, "vkCreateInstance failed (%d)", res);
        return 0;
    }

    uint32_t devCount = 0;
    g_vk.vkEnumeratePhysicalDevices(c->inst, &devCount, NULL);
    if (devCount == 0) {
        snprintf(errBuf, errCap, "No Vulkan physical devices");
        g_vk.vkDestroyInstance(c->inst, NULL);
        return 0;
    }
    VkPhysicalDevice devs[8];
    if (devCount > 8) devCount = 8;
    g_vk.vkEnumeratePhysicalDevices(c->inst, &devCount, devs);
    c->phys = devs[0];

    g_vk.vkGetPhysicalDeviceProperties(c->phys, &c->props);
    g_vk.vkGetPhysicalDeviceMemoryProperties(c->phys, &c->memProps);

    uint32_t qCount = 0;
    g_vk.vkGetPhysicalDeviceQueueFamilyProperties(c->phys, &qCount, NULL);
    VkQueueFamilyProperties qProps[16];
    if (qCount > 16) qCount = 16;
    g_vk.vkGetPhysicalDeviceQueueFamilyProperties(c->phys, &qCount, qProps);

    int foundQ = -1;
    for (uint32_t i = 0; i < qCount; i++) {
        if ((qProps[i].queueFlags & VK_QUEUE_COMPUTE_BIT) && qProps[i].queueCount > 0) {
            foundQ = (int)i;
            break;
        }
    }
    if (foundQ < 0) {
        snprintf(errBuf, errCap, "No Vulkan compute queue family");
        g_vk.vkDestroyInstance(c->inst, NULL);
        return 0;
    }
    c->queueFamily = (uint32_t)foundQ;

    float prio = 1.0f;
    VkDeviceQueueCreateInfo qci;
    memset(&qci, 0, sizeof(qci));
    qci.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
    qci.queueFamilyIndex = c->queueFamily;
    qci.queueCount = 1;
    qci.pQueuePriorities = &prio;

    VkDeviceCreateInfo dci;
    memset(&dci, 0, sizeof(dci));
    dci.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
    dci.queueCreateInfoCount = 1;
    dci.pQueueCreateInfos = &qci;

    res = g_vk.vkCreateDevice(c->phys, &dci, NULL, &c->dev);
    if (res != VK_SUCCESS) {
        snprintf(errBuf, errCap, "vkCreateDevice failed (%d)", res);
        g_vk.vkDestroyInstance(c->inst, NULL);
        return 0;
    }
    g_vk.vkGetDeviceQueue(c->dev, c->queueFamily, 0, &c->queue);
    return 1;
}

static void vk_ctx_destroy(VkCtx *c) {
    if (c->dev) g_vk.vkDestroyDevice(c->dev, NULL);
    if (c->inst) g_vk.vkDestroyInstance(c->inst, NULL);
    memset(c, 0, sizeof(*c));
}

static void sanitize_json_str(const char *src, char *dst, size_t cap) {
    size_t j = 0;
    for (size_t i = 0; src[i] && j + 2 < cap; i++) {
        char ch = src[i];
        if (ch == '"' || ch == '\\') {
            dst[j++] = '\\';
            dst[j++] = ch;
        } else if ((unsigned char)ch >= 32) {
            dst[j++] = ch;
        }
    }
    dst[j] = '\0';
}

/* ============================================================================
 * JNI 1: nativeGpuInfo() -> JSON with real Vulkan hardware specs
 * ============================================================================ */
__attribute__((visibility("default")))
JNIEXPORT jstring JNICALL
Java_dev_brocode_terminal_BroNativeCompute_nativeGpuInfo(JNIEnv *env, jclass cls) {
    (void)cls;
    char out[2048];
    char err[256];
    VkCtx c;
    if (!vk_ctx_init(&c, err, sizeof(err))) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"vulkanAvailable\":false,\"error\":\"%s\"}", err);
        return (*env)->NewStringUTF(env, out);
    }

    uint32_t apiMaj = (c.props.apiVersion >> 22) & 0x7Fu;
    uint32_t apiMin = (c.props.apiVersion >> 12) & 0x3FFu;
    uint32_t apiPat = c.props.apiVersion & 0xFFFu;

    uint64_t devLocalBytes = 0;
    for (uint32_t i = 0; i < c.memProps.memoryHeapCount; i++) {
        if (c.memProps.memoryHeaps[i].flags & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) {
            if (c.memProps.memoryHeaps[i].size > devLocalBytes) {
                devLocalBytes = c.memProps.memoryHeaps[i].size;
            }
        }
    }
    int hasUnified = 0;
    for (uint32_t i = 0; i < c.memProps.memoryTypeCount; i++) {
        VkFlags f = c.memProps.memoryTypes[i].propertyFlags;
        if ((f & (VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT)) ==
            (VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT | VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT)) {
            hasUnified = 1;
        }
    }

    char safeName[300];
    sanitize_json_str(c.props.deviceName, safeName, sizeof(safeName));

    snprintf(out, sizeof(out),
        "{\"ok\":true,\"vulkanAvailable\":true,"
        "\"deviceName\":\"%s\","
        "\"vendor\":\"%s\","
        "\"vendorId\":\"0x%04x\","
        "\"deviceType\":\"%s\","
        "\"apiVersion\":\"%u.%u.%u\","
        "\"driverVersion\":%u,"
        "\"computeQueueFamily\":%u,"
        "\"deviceLocalHeapMb\":%llu,"
        "\"unifiedZeroCopyMemory\":%s,"
        "\"maxComputeSharedMemoryBytes\":%u,"
        "\"maxComputeWorkGroupInvocations\":%u,"
        "\"maxComputeWorkGroupSize\":[%u,%u,%u],"
        "\"maxComputeWorkGroupCount\":[%u,%u,%u]}",
        safeName,
        vendor_name(c.props.vendorID),
        c.props.vendorID,
        device_type_name(c.props.deviceType),
        apiMaj, apiMin, apiPat,
        c.props.driverVersion,
        c.queueFamily,
        (unsigned long long)(devLocalBytes / (1024ULL * 1024ULL)),
        hasUnified ? "true" : "false",
        c.props.limits.maxComputeSharedMemorySize,
        c.props.limits.maxComputeWorkGroupInvocations,
        c.props.limits.maxComputeWorkGroupSize[0],
        c.props.limits.maxComputeWorkGroupSize[1],
        c.props.limits.maxComputeWorkGroupSize[2],
        c.props.limits.maxComputeWorkGroupCount[0],
        c.props.limits.maxComputeWorkGroupCount[1],
        c.props.limits.maxComputeWorkGroupCount[2]
    );

    vk_ctx_destroy(&c);
    return (*env)->NewStringUTF(env, out);
}

/* Deterministic test matrix entries for numerical verification */
static inline float mat_a_val(uint32_t r, uint32_t c) {
    return (float)((int)((r * 131u + c * 17u) % 97u) - 48) * 0.01f;
}
static inline float mat_b_val(uint32_t r, uint32_t c) {
    return (float)((int)((r * 29u + c * 83u) % 89u) - 44) * 0.01f;
}

static float verify_matmul_sample(const float *C, uint32_t N) {
    float maxErr = 0.0f;
    uint32_t coords[8][2] = {
        {0, 0}, {0, N - 1}, {N - 1, 0}, {N - 1, N - 1},
        {N / 2, N / 2}, {N / 3, (2 * N) / 3}, {7 % N, 13 % N}, {N - 5, N / 4}
    };
    for (int s = 0; s < 8; s++) {
        uint32_t r = coords[s][0];
        uint32_t c = coords[s][1];
        double ref = 0.0;
        for (uint32_t k = 0; k < N; k++) {
            ref += (double)mat_a_val(r, k) * (double)mat_b_val(k, c);
        }
        float got = C[(size_t)r * N + c];
        float diff = got - (float)ref;
        if (diff < 0.0f) diff = -diff;
        if (diff > maxErr) maxErr = diff;
    }
    return maxErr;
}

/* ============================================================================
 * JNI 2: nativeGpuMatmul(n, iterations) -> Real Tiled 16x16 SPIR-V Vulkan GEMM
 * ============================================================================ */
__attribute__((visibility("default")))
JNIEXPORT jstring JNICALL
Java_dev_brocode_terminal_BroNativeCompute_nativeGpuMatmul(JNIEnv *env, jclass cls, jint jN, jint jIters) {
    (void)cls;
    char out[2048];
    char err[256];

    uint32_t N = (uint32_t)((jN < 64) ? 64 : (jN > 2048 ? 2048 : jN));
    N = (N + 63u) & ~63u;
    int iters = (jIters < 1) ? 1 : (jIters > 50 ? 50 : jIters);

    double tTotal0 = now_ms();
    VkCtx c;
    if (!vk_ctx_init(&c, err, sizeof(err))) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"%s\"}", err);
        return (*env)->NewStringUTF(env, out);
    }

    VkDeviceSize bufBytes = (VkDeviceSize)N * (VkDeviceSize)N * sizeof(float);
    VkBuffer bufA = 0, bufB = 0, bufC = 0;
    VkDeviceMemory memA = 0, memB = 0, memC = 0;

    if (!create_storage_buffer(c.dev, &c.memProps, bufBytes, &bufA, &memA) ||
        !create_storage_buffer(c.dev, &c.memProps, bufBytes, &bufB, &memB) ||
        !create_storage_buffer(c.dev, &c.memProps, bufBytes, &bufC, &memC)) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"Failed to allocate Vulkan storage buffers\"}");
        goto cleanup_bufs;
    }

    /* Populate A & B directly into unified/host-visible GPU memory */
    double tUp0 = now_ms();
    float *pA = NULL, *pB = NULL, *pC = NULL;
    if (g_vk.vkMapMemory(c.dev, memA, 0, VK_WHOLE_SIZE, 0, (void **)&pA) != VK_SUCCESS || !pA ||
        g_vk.vkMapMemory(c.dev, memB, 0, VK_WHOLE_SIZE, 0, (void **)&pB) != VK_SUCCESS || !pB) {
        if (pA) g_vk.vkUnmapMemory(c.dev, memA);
        if (pB) g_vk.vkUnmapMemory(c.dev, memB);
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkMapMemory failed on input buffers\"}");
        goto cleanup_bufs;
    }
    for (uint32_t r = 0; r < N; r++) {
        size_t base = (size_t)r * N;
        for (uint32_t col = 0; col < N; col++) {
            pA[base + col] = mat_a_val(r, col);
            pB[base + col] = mat_b_val(r, col);
        }
    }
    g_vk.vkUnmapMemory(c.dev, memA);
    g_vk.vkUnmapMemory(c.dev, memB);
    double uploadMs = now_ms() - tUp0;

    /* Create shader module + pipeline */
    double tPipe0 = now_ms();
    VkShaderModule sm = 0;
    VkShaderModuleCreateInfo smci;
    memset(&smci, 0, sizeof(smci));
    smci.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
    smci.codeSize = SPV_MATMUL_TILED_16X16_BYTES;
    smci.pCode = SPV_MATMUL_TILED_16X16;
    VkResult vr = g_vk.vkCreateShaderModule(c.dev, &smci, NULL, &sm);
    if (vr != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkCreateShaderModule failed (%d)\"}", vr);
        goto cleanup_bufs;
    }

    VkDescriptorSetLayoutBinding bindings[3];
    memset(bindings, 0, sizeof(bindings));
    for (uint32_t i = 0; i < 3; i++) {
        bindings[i].binding = i;
        bindings[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        bindings[i].descriptorCount = 1;
        bindings[i].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    }
    VkDescriptorSetLayout dsl = 0;
    VkDescriptorSetLayoutCreateInfo dslci;
    memset(&dslci, 0, sizeof(dslci));
    dslci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
    dslci.bindingCount = 3;
    dslci.pBindings = bindings;
    g_vk.vkCreateDescriptorSetLayout(c.dev, &dslci, NULL, &dsl);

    VkPushConstantRange pcr;
    pcr.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    pcr.offset = 0;
    pcr.size = sizeof(uint32_t);

    VkPipelineLayout pl = 0;
    VkPipelineLayoutCreateInfo plci;
    memset(&plci, 0, sizeof(plci));
    plci.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
    plci.setLayoutCount = 1;
    plci.pSetLayouts = &dsl;
    plci.pushConstantRangeCount = 1;
    plci.pPushConstantRanges = &pcr;
    g_vk.vkCreatePipelineLayout(c.dev, &plci, NULL, &pl);

    VkPipeline pipe = 0;
    VkComputePipelineCreateInfo cpci;
    memset(&cpci, 0, sizeof(cpci));
    cpci.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;
    cpci.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    cpci.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    cpci.stage.module = sm;
    cpci.stage.pName = "main";
    cpci.layout = pl;
    vr = g_vk.vkCreateComputePipelines(c.dev, 0, 1, &cpci, NULL, &pipe);
    double pipeMs = now_ms() - tPipe0;
    if (vr != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkCreateComputePipelines failed (%d)\"}", vr);
        g_vk.vkDestroyPipelineLayout(c.dev, pl, NULL);
        g_vk.vkDestroyDescriptorSetLayout(c.dev, dsl, NULL);
        g_vk.vkDestroyShaderModule(c.dev, sm, NULL);
        goto cleanup_bufs;
    }

    VkDescriptorPoolSize dps = { VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 3 };
    VkDescriptorPool dp = 0;
    VkDescriptorPoolCreateInfo dpci;
    memset(&dpci, 0, sizeof(dpci));
    dpci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
    dpci.maxSets = 1;
    dpci.poolSizeCount = 1;
    dpci.pPoolSizes = &dps;
    VkCommandPool cp = 0;
    VkCommandBuffer cb = NULL;
    VkFence fence = 0;
    if (g_vk.vkCreateDescriptorPool(c.dev, &dpci, NULL, &dp) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkCreateDescriptorPool failed\"}");
        goto cleanup_matmul_pipe;
    }

    VkDescriptorSet ds = 0;
    VkDescriptorSetAllocateInfo dsai;
    memset(&dsai, 0, sizeof(dsai));
    dsai.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
    dsai.descriptorPool = dp;
    dsai.descriptorSetCount = 1;
    dsai.pSetLayouts = &dsl;
    if (g_vk.vkAllocateDescriptorSets(c.dev, &dsai, &ds) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkAllocateDescriptorSets failed\"}");
        goto cleanup_matmul_pipe;
    }

    VkDescriptorBufferInfo dbis[3] = {
        { bufA, 0, bufBytes },
        { bufB, 0, bufBytes },
        { bufC, 0, bufBytes },
    };
    VkWriteDescriptorSet wds[3];
    memset(wds, 0, sizeof(wds));
    for (uint32_t i = 0; i < 3; i++) {
        wds[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        wds[i].dstSet = ds;
        wds[i].dstBinding = i;
        wds[i].descriptorCount = 1;
        wds[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        wds[i].pBufferInfo = &dbis[i];
    }
    g_vk.vkUpdateDescriptorSets(c.dev, 3, wds, 0, NULL);

    /* Command pool + buffer + fence */
    VkCommandPoolCreateInfo cmdpci;
    memset(&cmdpci, 0, sizeof(cmdpci));
    cmdpci.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    cmdpci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    cmdpci.queueFamilyIndex = c.queueFamily;
    if (g_vk.vkCreateCommandPool(c.dev, &cmdpci, NULL, &cp) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkCreateCommandPool failed\"}");
        goto cleanup_matmul_pipe;
    }

    VkCommandBufferAllocateInfo cbai;
    memset(&cbai, 0, sizeof(cbai));
    cbai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cbai.commandPool = cp;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 1;
    if (g_vk.vkAllocateCommandBuffers(c.dev, &cbai, &cb) != VK_SUCCESS || !cb) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkAllocateCommandBuffers failed\"}");
        goto cleanup_matmul_pipe;
    }

    VkFenceCreateInfo fci;
    memset(&fci, 0, sizeof(fci));
    fci.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    if (g_vk.vkCreateFence(c.dev, &fci, NULL, &fence) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkCreateFence failed\"}");
        goto cleanup_matmul_pipe;
    }

    /* Record once (reusable command buffer!) */
    VkCommandBufferBeginInfo cbbi;
    memset(&cbbi, 0, sizeof(cbbi));
    cbbi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    if (g_vk.vkBeginCommandBuffer(cb, &cbbi) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkBeginCommandBuffer failed\"}");
        goto cleanup_matmul_pipe;
    }
    g_vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipe);
    g_vk.vkCmdBindDescriptorSets(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pl, 0, 1, &ds, 0, NULL);
    g_vk.vkCmdPushConstants(cb, pl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(uint32_t), &N);
    g_vk.vkCmdDispatch(cb, N / 64u, N / 64u, 1u);
    if (g_vk.vkEndCommandBuffer(cb) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkEndCommandBuffer failed\"}");
        goto cleanup_matmul_pipe;
    }

    VkSubmitInfo si;
    memset(&si, 0, sizeof(si));
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.commandBufferCount = 1;
    si.pCommandBuffers = &cb;

    /* 1 warmup dispatch */
    VkResult subRes = g_vk.vkQueueSubmit(c.queue, 1, &si, fence);
    VkResult waitRes = (subRes == VK_SUCCESS) ? g_vk.vkWaitForFences(c.dev, 1, &fence, 1, 10000000000ULL) : subRes;
    if (waitRes != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"Vulkan GPU dispatch failed (%d)\"}", waitRes);
        goto cleanup_matmul_pipe;
    }
    g_vk.vkResetFences(c.dev, 1, &fence);

    /* Timed dispatches */
    double minMs = 1e18, sumMs = 0.0;
    for (int it = 0; it < iters; it++) {
        double t0 = now_ms();
        subRes = g_vk.vkQueueSubmit(c.queue, 1, &si, fence);
        waitRes = (subRes == VK_SUCCESS) ? g_vk.vkWaitForFences(c.dev, 1, &fence, 1, 10000000000ULL) : subRes;
        double dt = now_ms() - t0;
        if (waitRes != VK_SUCCESS) {
            snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"Vulkan GPU timed run failed (%d)\"}", waitRes);
            goto cleanup_matmul_pipe;
        }
        g_vk.vkResetFences(c.dev, 1, &fence);
        sumMs += dt;
        if (dt < minMs) minMs = dt;
    }
    double avgMs = sumMs / (double)iters;

    /* Readback & verify exact numerical accuracy */
    if (g_vk.vkMapMemory(c.dev, memC, 0, VK_WHOLE_SIZE, 0, (void **)&pC) != VK_SUCCESS || !pC) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkMapMemory failed on output buffer\"}");
        goto cleanup_matmul_pipe;
    }
    float maxErr = verify_matmul_sample(pC, N);
    float c00 = pC[0];
    g_vk.vkUnmapMemory(c.dev, memC);

    double flops = 2.0 * (double)N * (double)N * (double)N;
    double gflopsAvg = (flops / (avgMs * 1e-3)) * 1e-9;
    double gflopsPeak = (flops / (minMs * 1e-3)) * 1e-9;
    double totalMs = now_ms() - tTotal0;

    char safeName[300];
    sanitize_json_str(c.props.deviceName, safeName, sizeof(safeName));

    snprintf(out, sizeof(out),
        "{\"ok\":true,\"engine\":\"vulkan-gpu\",\"gpu\":\"%s\","
        "\"n\":%u,\"iterations\":%d,"
        "\"gpuAvgMs\":%.3f,\"gpuMinMs\":%.3f,"
        "\"gflopsAvg\":%.2f,\"gflopsPeak\":%.2f,"
        "\"uploadMs\":%.2f,\"pipelineMs\":%.2f,\"totalMs\":%.2f,"
        "\"maxAbsError\":%.6f,\"verified\":%s,\"sampleC00\":%.4f}",
        safeName, N, iters,
        avgMs, minMs, gflopsAvg, gflopsPeak,
        uploadMs, pipeMs, totalMs,
        maxErr, (maxErr < 1e-2f) ? "true" : "false", c00
    );

cleanup_matmul_pipe:
    g_vk.vkDestroyFence(c.dev, fence, NULL);
    g_vk.vkDestroyCommandPool(c.dev, cp, NULL);
    g_vk.vkDestroyDescriptorPool(c.dev, dp, NULL);
    g_vk.vkDestroyPipeline(c.dev, pipe, NULL);
    g_vk.vkDestroyPipelineLayout(c.dev, pl, NULL);
    g_vk.vkDestroyDescriptorSetLayout(c.dev, dsl, NULL);
    g_vk.vkDestroyShaderModule(c.dev, sm, NULL);

cleanup_bufs:
    if (memC) g_vk.vkFreeMemory(c.dev, memC, NULL);
    if (memB) g_vk.vkFreeMemory(c.dev, memB, NULL);
    if (memA) g_vk.vkFreeMemory(c.dev, memA, NULL);
    if (bufC) g_vk.vkDestroyBuffer(c.dev, bufC, NULL);
    if (bufB) g_vk.vkDestroyBuffer(c.dev, bufB, NULL);
    if (bufA) g_vk.vkDestroyBuffer(c.dev, bufA, NULL);
    vk_ctx_destroy(&c);
    return (*env)->NewStringUTF(env, out);
}

/* ============================================================================
 * JNI 3: nativeGpuFma(count, iters) -> Real Peak FP32 FMA Throughput Shader
 * ============================================================================ */
static float cpu_fma_ref(float x0, uint32_t iters) {
    float a = x0, b = x0 + 0.1f, c = x0 + 0.2f, d = x0 + 0.3f;
    for (uint32_t i = 0; i < iters; i++) {
        for (int u = 0; u < 4; u++) a = a * 0.999987f + 0.000137f;
        for (int u = 0; u < 4; u++) b = b * 1.000011f - 0.000113f;
        for (int u = 0; u < 4; u++) c = c * 0.999987f + 0.000113f;
        for (int u = 0; u < 4; u++) d = d * 1.000011f - 0.000137f;
    }
    return (a + b) + (c + d);
}

__attribute__((visibility("default")))
JNIEXPORT jstring JNICALL
Java_dev_brocode_terminal_BroNativeCompute_nativeGpuFma(JNIEnv *env, jclass cls, jint jCount, jint jIters) {
    (void)cls;
    char out[2048];
    char err[256];

    uint32_t count = (uint32_t)((jCount < 65536) ? 65536 : (jCount > 4194304 ? 4194304 : jCount));
    count = (count + 255u) & ~255u;
    uint32_t iters = (uint32_t)((jIters < 100) ? 100 : (jIters > 50000 ? 50000 : jIters));

    VkCtx c;
    if (!vk_ctx_init(&c, err, sizeof(err))) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"%s\"}", err);
        return (*env)->NewStringUTF(env, out);
    }

    VkDeviceSize bufBytes = (VkDeviceSize)count * sizeof(float);
    VkBuffer bufIn = 0, bufOut = 0;
    VkDeviceMemory memIn = 0, memOut = 0;
    if (!create_storage_buffer(c.dev, &c.memProps, bufBytes, &bufIn, &memIn) ||
        !create_storage_buffer(c.dev, &c.memProps, bufBytes, &bufOut, &memOut)) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"Buffer alloc failed\"}");
        goto done_fma;
    }

    float *pIn = NULL, *pOut = NULL;
    if (g_vk.vkMapMemory(c.dev, memIn, 0, VK_WHOLE_SIZE, 0, (void **)&pIn) != VK_SUCCESS || !pIn) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkMapMemory failed on FMA input\"}");
        goto done_fma;
    }
    for (uint32_t i = 0; i < count; i++) {
        pIn[i] = 0.5f + (float)(i % 1024u) * 0.001f;
    }
    g_vk.vkUnmapMemory(c.dev, memIn);

    VkShaderModule sm = 0;
    VkShaderModuleCreateInfo smci;
    memset(&smci, 0, sizeof(smci));
    smci.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
    smci.codeSize = SPV_FMA_THROUGHPUT_BYTES;
    smci.pCode = SPV_FMA_THROUGHPUT;
    if (g_vk.vkCreateShaderModule(c.dev, &smci, NULL, &sm) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkCreateShaderModule failed for FMA\"}");
        goto done_fma;
    }

    VkDescriptorSetLayoutBinding bindings[2];
    memset(bindings, 0, sizeof(bindings));
    for (uint32_t i = 0; i < 2; i++) {
        bindings[i].binding = i;
        bindings[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        bindings[i].descriptorCount = 1;
        bindings[i].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    }
    VkDescriptorSetLayout dsl = 0;
    VkDescriptorSetLayoutCreateInfo dslci;
    memset(&dslci, 0, sizeof(dslci));
    dslci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
    dslci.bindingCount = 2;
    dslci.pBindings = bindings;
    g_vk.vkCreateDescriptorSetLayout(c.dev, &dslci, NULL, &dsl);

    uint32_t pushData[2] = { count, iters };
    VkPushConstantRange pcr = { VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pushData) };
    VkPipelineLayout pl = 0;
    VkPipelineLayoutCreateInfo plci;
    memset(&plci, 0, sizeof(plci));
    plci.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
    plci.setLayoutCount = 1;
    plci.pSetLayouts = &dsl;
    plci.pushConstantRangeCount = 1;
    plci.pPushConstantRanges = &pcr;
    g_vk.vkCreatePipelineLayout(c.dev, &plci, NULL, &pl);

    VkPipeline pipe = 0;
    VkComputePipelineCreateInfo cpci;
    memset(&cpci, 0, sizeof(cpci));
    cpci.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;
    cpci.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    cpci.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    cpci.stage.module = sm;
    cpci.stage.pName = "main";
    cpci.layout = pl;
    VkResult vr = g_vk.vkCreateComputePipelines(c.dev, 0, 1, &cpci, NULL, &pipe);
    if (vr != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkCreateComputePipelines failed (%d)\"}", vr);
        g_vk.vkDestroyPipelineLayout(c.dev, pl, NULL);
        g_vk.vkDestroyDescriptorSetLayout(c.dev, dsl, NULL);
        g_vk.vkDestroyShaderModule(c.dev, sm, NULL);
        goto done_fma;
    }

    VkDescriptorPoolSize dps = { VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 2 };
    VkDescriptorPool dp = 0;
    VkDescriptorPoolCreateInfo dpci;
    memset(&dpci, 0, sizeof(dpci));
    dpci.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
    dpci.maxSets = 1;
    dpci.poolSizeCount = 1;
    dpci.pPoolSizes = &dps;
    VkCommandPool cp = 0;
    VkCommandBuffer cb = NULL;
    VkFence fence = 0;
    if (g_vk.vkCreateDescriptorPool(c.dev, &dpci, NULL, &dp) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkCreateDescriptorPool failed for FMA\"}");
        goto cleanup_fma_pipe;
    }

    VkDescriptorSet ds = 0;
    VkDescriptorSetAllocateInfo dsai;
    memset(&dsai, 0, sizeof(dsai));
    dsai.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
    dsai.descriptorPool = dp;
    dsai.descriptorSetCount = 1;
    dsai.pSetLayouts = &dsl;
    if (g_vk.vkAllocateDescriptorSets(c.dev, &dsai, &ds) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkAllocateDescriptorSets failed for FMA\"}");
        goto cleanup_fma_pipe;
    }

    VkDescriptorBufferInfo dbis[2] = { { bufIn, 0, bufBytes }, { bufOut, 0, bufBytes } };
    VkWriteDescriptorSet wds[2];
    memset(wds, 0, sizeof(wds));
    for (uint32_t i = 0; i < 2; i++) {
        wds[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        wds[i].dstSet = ds;
        wds[i].dstBinding = i;
        wds[i].descriptorCount = 1;
        wds[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        wds[i].pBufferInfo = &dbis[i];
    }
    g_vk.vkUpdateDescriptorSets(c.dev, 2, wds, 0, NULL);

    VkCommandPoolCreateInfo cmdpci;
    memset(&cmdpci, 0, sizeof(cmdpci));
    cmdpci.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    cmdpci.queueFamilyIndex = c.queueFamily;
    if (g_vk.vkCreateCommandPool(c.dev, &cmdpci, NULL, &cp) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkCreateCommandPool failed for FMA\"}");
        goto cleanup_fma_pipe;
    }

    VkCommandBufferAllocateInfo cbai;
    memset(&cbai, 0, sizeof(cbai));
    cbai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cbai.commandPool = cp;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 1;
    if (g_vk.vkAllocateCommandBuffers(c.dev, &cbai, &cb) != VK_SUCCESS || !cb) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkAllocateCommandBuffers failed for FMA\"}");
        goto cleanup_fma_pipe;
    }

    VkFenceCreateInfo fci;
    memset(&fci, 0, sizeof(fci));
    fci.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    if (g_vk.vkCreateFence(c.dev, &fci, NULL, &fence) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkCreateFence failed for FMA\"}");
        goto cleanup_fma_pipe;
    }

    VkCommandBufferBeginInfo cbbi;
    memset(&cbbi, 0, sizeof(cbbi));
    cbbi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    if (g_vk.vkBeginCommandBuffer(cb, &cbbi) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkBeginCommandBuffer failed for FMA\"}");
        goto cleanup_fma_pipe;
    }
    g_vk.vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pipe);
    g_vk.vkCmdBindDescriptorSets(cb, VK_PIPELINE_BIND_POINT_COMPUTE, pl, 0, 1, &ds, 0, NULL);
    g_vk.vkCmdPushConstants(cb, pl, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pushData), pushData);
    g_vk.vkCmdDispatch(cb, count / 256u, 1u, 1u);
    if (g_vk.vkEndCommandBuffer(cb) != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkEndCommandBuffer failed for FMA\"}");
        goto cleanup_fma_pipe;
    }

    VkSubmitInfo si;
    memset(&si, 0, sizeof(si));
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.commandBufferCount = 1;
    si.pCommandBuffers = &cb;

    /* Warmup */
    VkResult fmaSub = g_vk.vkQueueSubmit(c.queue, 1, &si, fence);
    VkResult fmaWait = (fmaSub == VK_SUCCESS) ? g_vk.vkWaitForFences(c.dev, 1, &fence, 1, 10000000000ULL) : fmaSub;
    if (fmaWait != VK_SUCCESS) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"Vulkan FMA warmup failed (%d)\"}", fmaWait);
        goto cleanup_fma_pipe;
    }
    g_vk.vkResetFences(c.dev, 1, &fence);

    /* 3 timed runs */
    double minMs = 1e18, sumMs = 0.0;
    for (int r = 0; r < 3; r++) {
        double t0 = now_ms();
        fmaSub = g_vk.vkQueueSubmit(c.queue, 1, &si, fence);
        fmaWait = (fmaSub == VK_SUCCESS) ? g_vk.vkWaitForFences(c.dev, 1, &fence, 1, 10000000000ULL) : fmaSub;
        double dt = now_ms() - t0;
        if (fmaWait != VK_SUCCESS) {
            snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"Vulkan FMA dispatch failed (%d)\"}", fmaWait);
            goto cleanup_fma_pipe;
        }
        g_vk.vkResetFences(c.dev, 1, &fence);
        if (dt < 0.001) dt = 0.001;
        sumMs += dt;
        if (dt < minMs) minMs = dt;
    }
    double avgMs = sumMs / 3.0;

    if (g_vk.vkMapMemory(c.dev, memOut, 0, VK_WHOLE_SIZE, 0, (void **)&pOut) != VK_SUCCESS || !pOut) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"vkMapMemory failed on FMA output\"}");
        goto cleanup_fma_pipe;
    }
    float maxErr = 0.0f;
    for (uint32_t i = 0; i < 16; i++) {
        float x0 = 0.5f + (float)(i % 1024u) * 0.001f;
        float ref = cpu_fma_ref(x0, iters);
        float diff = pOut[i] - ref;
        if (diff < 0.0f) diff = -diff;
        if (diff > maxErr) maxErr = diff;
    }
    g_vk.vkUnmapMemory(c.dev, memOut);

    /* 16 FMAs = 32 FLOPs per iteration per thread */
    double totalFlops = (double)count * (double)iters * 32.0;
    double gflopsAvg = (totalFlops / (avgMs * 1e-3)) * 1e-9;
    double gflopsPeak = (totalFlops / (minMs * 1e-3)) * 1e-9;

    char safeName[300];
    sanitize_json_str(c.props.deviceName, safeName, sizeof(safeName));

    snprintf(out, sizeof(out),
        "{\"ok\":true,\"engine\":\"vulkan-gpu-fma\",\"gpu\":\"%s\","
        "\"threads\":%u,\"itersPerThread\":%u,"
        "\"gpuAvgMs\":%.3f,\"gpuMinMs\":%.3f,"
        "\"gflopsAvg\":%.2f,\"gflopsPeak\":%.2f,"
        "\"maxAbsError\":%.6f,\"verified\":%s}",
        safeName, count, iters,
        avgMs, minMs, gflopsAvg, gflopsPeak,
        maxErr, (maxErr < 1e-2f) ? "true" : "false"
    );

cleanup_fma_pipe:
    if (fence) g_vk.vkDestroyFence(c.dev, fence, NULL);
    if (cp) g_vk.vkDestroyCommandPool(c.dev, cp, NULL);
    if (dp) g_vk.vkDestroyDescriptorPool(c.dev, dp, NULL);
    if (pipe) g_vk.vkDestroyPipeline(c.dev, pipe, NULL);
    if (pl) g_vk.vkDestroyPipelineLayout(c.dev, pl, NULL);
    if (dsl) g_vk.vkDestroyDescriptorSetLayout(c.dev, dsl, NULL);
    if (sm) g_vk.vkDestroyShaderModule(c.dev, sm, NULL);

done_fma:
    if (memOut) g_vk.vkFreeMemory(c.dev, memOut, NULL);
    if (memIn) g_vk.vkFreeMemory(c.dev, memIn, NULL);
    if (bufOut) g_vk.vkDestroyBuffer(c.dev, bufOut, NULL);
    if (bufIn) g_vk.vkDestroyBuffer(c.dev, bufIn, NULL);
    vk_ctx_destroy(&c);
    return (*env)->NewStringUTF(env, out);
}

/* ============================================================================
 * JNI 4: nativeCpuMatmul(n, threads, iterations) -> Zero-PRoot Multi-Core NEON
 * ============================================================================ */
typedef struct {
    const float *A;
    const float *B;
    float *C;
    uint32_t N;
    uint32_t rowStart;
    uint32_t rowEnd;
} CpuMatmulTask;

static void *cpu_matmul_worker(void *arg) {
    CpuMatmulTask *t = (CpuMatmulTask *)arg;
    const uint32_t N = t->N;
    const float *__restrict__ A = t->A;
    const float *__restrict__ B = t->B;
    float *__restrict__ C = t->C;

    /* Cache-friendly ikj loop -> GCC auto-vectorizes inner j loop with ARM64 NEON fmla.4s */
    for (uint32_t i = t->rowStart; i < t->rowEnd; i++) {
        float *__restrict__ crow = C + (size_t)i * N;
        for (uint32_t j = 0; j < N; j++) crow[j] = 0.0f;
        const float *__restrict__ arow = A + (size_t)i * N;
        for (uint32_t k = 0; k < N; k++) {
            float aik = arow[k];
            const float *__restrict__ brow = B + (size_t)k * N;
            for (uint32_t j = 0; j < N; j++) {
                crow[j] += aik * brow[j];
            }
        }
    }
    return NULL;
}

__attribute__((visibility("default")))
JNIEXPORT jstring JNICALL
Java_dev_brocode_terminal_BroNativeCompute_nativeCpuMatmul(JNIEnv *env, jclass cls, jint jN, jint jThreads, jint jIters) {
    (void)cls;
    char out[1024];

    uint32_t N = (uint32_t)((jN < 64) ? 64 : (jN > 2048 ? 2048 : jN));
    N = (N + 15u) & ~15u;
    int threads = (jThreads < 1) ? 1 : (jThreads > 16 ? 16 : jThreads);
    int iters = (jIters < 1) ? 1 : (jIters > 20 ? 20 : jIters);

    size_t elems = (size_t)N * N;
    float *A = (float *)malloc(elems * sizeof(float));
    float *B = (float *)malloc(elems * sizeof(float));
    float *C = (float *)malloc(elems * sizeof(float));
    if (!A || !B || !C) {
        free(A); free(B); free(C);
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"malloc failed\"}");
        return (*env)->NewStringUTF(env, out);
    }

    for (uint32_t r = 0; r < N; r++) {
        size_t base = (size_t)r * N;
        for (uint32_t col = 0; col < N; col++) {
            A[base + col] = mat_a_val(r, col);
            B[base + col] = mat_b_val(r, col);
        }
    }

    bro_pthread_t tids[16];
    int spawned[16];
    CpuMatmulTask tasks[16];
    double minMs = 1e18, sumMs = 0.0;

    for (int it = 0; it < iters; it++) {
        memset(tids, 0, sizeof(tids));
        memset(spawned, 0, sizeof(spawned));
        double t0 = now_ms();
        uint32_t rowsPer = N / (uint32_t)threads;
        for (int ti = 0; ti < threads; ti++) {
            tasks[ti].A = A;
            tasks[ti].B = B;
            tasks[ti].C = C;
            tasks[ti].N = N;
            tasks[ti].rowStart = (uint32_t)ti * rowsPer;
            tasks[ti].rowEnd = (ti == threads - 1) ? N : (uint32_t)(ti + 1) * rowsPer;
            if (ti > 0) {
                if (pthread_create(&tids[ti], NULL, cpu_matmul_worker, &tasks[ti]) == 0) {
                    spawned[ti] = 1;
                } else {
                    /* Fallback: execute inline on current thread if pthread_create fails */
                    cpu_matmul_worker(&tasks[ti]);
                }
            }
        }
        cpu_matmul_worker(&tasks[0]);
        for (int ti = 1; ti < threads; ti++) {
            if (spawned[ti]) {
                pthread_join(tids[ti], NULL);
            }
        }
        double dt = now_ms() - t0;
        if (dt < 0.001) dt = 0.001;
        sumMs += dt;
        if (dt < minMs) minMs = dt;
    }

    double avgMs = sumMs / (double)iters;
    float maxErr = verify_matmul_sample(C, N);
    float c00 = C[0];
    double flops = 2.0 * (double)N * (double)N * (double)N;
    double gflopsAvg = (flops / (avgMs * 1e-3)) * 1e-9;
    double gflopsPeak = (flops / (minMs * 1e-3)) * 1e-9;

    snprintf(out, sizeof(out),
        "{\"ok\":true,\"engine\":\"native-host-cpu-neon\",\"threads\":%d,"
        "\"n\":%u,\"iterations\":%d,"
        "\"cpuAvgMs\":%.3f,\"cpuMinMs\":%.3f,"
        "\"gflopsAvg\":%.2f,\"gflopsPeak\":%.2f,"
        "\"maxAbsError\":%.6f,\"verified\":%s,\"sampleC00\":%.4f}",
        threads, N, iters, avgMs, minMs, gflopsAvg, gflopsPeak,
        maxErr, (maxErr < 1e-2f) ? "true" : "false", c00
    );

    free(A); free(B); free(C);
    return (*env)->NewStringUTF(env, out);
}

/* ============================================================================
 * JNI 5: nativeFsBench(rootPath, hashContents) -> Zero-PRoot Raw-Syscall FS Scan
 * ============================================================================ */
typedef struct {
    uint64_t dirs;
    uint64_t files;
    uint64_t symlinks;
    uint64_t statCalls;
    uint64_t totalBytes;
    uint64_t contentHash;
    int hashContents;
    uint8_t *ioBuf;
} FsStats;

static void fs_walk(int dirfd, FsStats *st, int depth) {
    if (depth > 48) return;
    /* Heap-allocate getdents64 buffer so 48 levels of recursion never overflow Android's thread stack */
    uint8_t *dentBuf = (uint8_t *)malloc(16384);
    if (!dentBuf) return;
    for (;;) {
        int64_t nread = sys_call4(SYS_getdents64, dirfd, (int64_t)dentBuf, 16384, 0);
        if (nread <= 0) break;
        int64_t pos = 0;
        while (pos + (int64_t)sizeof(struct k_dirent64) <= nread) {
            struct k_dirent64 *d = (struct k_dirent64 *)(dentBuf + pos);
            if (d->d_reclen < sizeof(struct k_dirent64) || pos + d->d_reclen > nread) break;
            pos += d->d_reclen;
            const char *name = d->d_name;
            if (name[0] == '.' && (name[1] == '\0' || (name[1] == '.' && name[2] == '\0'))) {
                continue;
            }
            struct k_stat sb;
            int64_t sr = sys_call4(SYS_newfstatat, dirfd, (int64_t)name, (int64_t)&sb, AT_SYMLINK_NOFOLLOW);
            st->statCalls++;
            if (sr < 0) continue;

            uint32_t ftype = sb.st_mode & S_IFMT;
            if (ftype == S_IFDIR) {
                st->dirs++;
                int64_t subfd = sys_call4(SYS_openat, dirfd, (int64_t)name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC, 0);
                if (subfd >= 0) {
                    fs_walk((int)subfd, st, depth + 1);
                    sys_call4(SYS_close, subfd, 0, 0, 0);
                }
            } else if (ftype == S_IFREG) {
                st->files++;
                if (sb.st_size > 0) {
                    st->totalBytes += (uint64_t)sb.st_size;
                }
                if (st->hashContents && sb.st_size > 0 && sb.st_size <= (8 * 1024 * 1024)) {
                    int64_t ffd = sys_call4(SYS_openat, dirfd, (int64_t)name, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC, 0);
                    if (ffd >= 0) {
                        uint64_t h = st->contentHash;
                        for (;;) {
                            int64_t r = sys_call4(SYS_read, ffd, (int64_t)st->ioBuf, 65536, 0);
                            if (r <= 0) break;
                            for (int64_t bi = 0; bi < r; bi++) {
                                h ^= (uint64_t)st->ioBuf[bi];
                                h *= 1099511628211ULL;
                            }
                        }
                        st->contentHash = h;
                        sys_call4(SYS_close, ffd, 0, 0, 0);
                    }
                }
            } else if (ftype == S_IFLNK) {
                st->symlinks++;
            }
        }
    }
    free(dentBuf);
}

__attribute__((visibility("default")))
JNIEXPORT jstring JNICALL
Java_dev_brocode_terminal_BroNativeCompute_nativeFsBench(JNIEnv *env, jclass cls, jstring jPath, jboolean jHash) {
    (void)cls;
    char out[1024];
    const char *path = (*env)->GetStringUTFChars(env, jPath, NULL);
    if (!path) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"null path\"}");
        return (*env)->NewStringUTF(env, out);
    }

    int64_t rootFd = sys_call4(SYS_openat, AT_FDCWD, (int64_t)path, O_RDONLY | O_DIRECTORY | O_CLOEXEC, 0);
    if (rootFd < 0) {
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"openat failed\",\"errno\":%lld}", (long long)(-rootFd));
        (*env)->ReleaseStringUTFChars(env, jPath, path);
        return (*env)->NewStringUTF(env, out);
    }

    FsStats st;
    memset(&st, 0, sizeof(st));
    st.contentHash = 14695981039346656037ULL;
    st.hashContents = jHash ? 1 : 0;
    st.ioBuf = (uint8_t *)malloc(65536);
    if (!st.ioBuf) {
        sys_call4(SYS_close, rootFd, 0, 0, 0);
        (*env)->ReleaseStringUTFChars(env, jPath, path);
        snprintf(out, sizeof(out), "{\"ok\":false,\"error\":\"malloc ioBuf failed\"}");
        return (*env)->NewStringUTF(env, out);
    }

    double t0 = now_ms();
    fs_walk((int)rootFd, &st, 0);
    double elapsedMs = now_ms() - t0;

    sys_call4(SYS_close, rootFd, 0, 0, 0);
    free(st.ioBuf);
    (*env)->ReleaseStringUTFChars(env, jPath, path);

    double statsPerSec = (elapsedMs > 0.001) ? ((double)st.statCalls / (elapsedMs * 1e-3)) : 0.0;
    snprintf(out, sizeof(out),
        "{\"ok\":true,\"engine\":\"native-host-zero-proot-fs\","
        "\"dirs\":%llu,\"files\":%llu,\"symlinks\":%llu,"
        "\"statCalls\":%llu,\"totalBytes\":%llu,"
        "\"elapsedMs\":%.3f,\"statsPerSec\":%.0f,"
        "\"hashContents\":%s,\"fnv1a64\":\"%016llx\"}",
        (unsigned long long)st.dirs,
        (unsigned long long)st.files,
        (unsigned long long)st.symlinks,
        (unsigned long long)st.statCalls,
        (unsigned long long)st.totalBytes,
        elapsedMs,
        statsPerSec,
        st.hashContents ? "true" : "false",
        (unsigned long long)st.contentHash
    );
    return (*env)->NewStringUTF(env, out);
}
