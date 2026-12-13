"""DXVK Native D3D9 with the port's Android WSI, and the port's x86 ABI adapter (the bridge).

DXVK is built from upstream REVISION (fetched by tools/fetch_sources.py into build/src/dxvk, every file checked
against dependencies-dxvk.json) with the overlays below and dxvk/wsi_android.cpp, using meson and glslang
from build/host-tools (python/ with mesonbuild, glslang/bin; also fetched). The bridge is compiled with the NDK."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

import toolchain as local_paths

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "build/src/dxvk"   # fetched at the pinned revision (tools/fetch_sources.py)
WORK = ROOT / "build/dxvk-source"
OUT = ROOT / "build/dxvk"
REVISION = "0cf05780abd7250c2cd713b7749cf32180157cf5"
SDK = Path(os.environ.get("ANDROID_SDK_ROOT", Path.home() / "AppData/Local/Android/Sdk"))
NDK = SDK / "ndk/27.2.12479018"
LLVM = NDK / "toolchains/llvm/prebuilt/windows-x86_64/bin"
OVERLAY_TEXT = {}

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def write(path, value):
    data = value.encode() if isinstance(value, str) else value
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists() or path.read_bytes() != data:
        path.write_bytes(data)

def replace(path, before, after):
    value = OVERLAY_TEXT.get(path)
    if value is None:
        value = (SOURCE / path.relative_to(WORK)).read_text(encoding="utf-8")
    if value.count(before) != 1:
        raise ValueError(f"DXVK overlay context mismatch: {path}: {before[:80]}")
    OVERLAY_TEXT[path] = value.replace(before, after)

def replace_all(path, before, after, count):
    value = OVERLAY_TEXT.get(path)
    if value is None:
        value = (SOURCE / path.relative_to(WORK)).read_text(encoding="utf-8")
    if value.count(before) != count:
        raise ValueError(f"DXVK overlay context mismatch: {path}: {before[:80]}")
    OVERLAY_TEXT[path] = value.replace(before, after)

def run(args, **kwargs):
    print(subprocess.list2cmdline([str(x) for x in args]), flush=True)
    subprocess.run([str(x) for x in args], check=True, **kwargs)

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jobs", type=int, default=6)
    parser.add_argument("--mali-compat", action="store_true", help="record a mali-compat build; feature gating is per-device at runtime")
    parser.add_argument("--host-tools", type=Path, default=ROOT / "build/host-tools",
                        help="a folder with python/ (mesonbuild) and glslang/bin (tools/fetch_sources.py makes it)")
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    pins = json.loads((ROOT / "dependencies-dxvk.json").read_text())
    if True:
        if not (SOURCE / "meson.build").is_file():
            raise SystemExit("DXVK sources missing: run python tools/fetch_sources.py")
        pristine = {}
        for name, expected in pins["source_files"].items():
            path = SOURCE / name
            if sha(path) != expected:
                raise ValueError("DXVK source hash mismatch: " + name)
            pristine[WORK / name] = path.read_bytes()
        replace(WORK / "meson.build", "  if (not lib_sdl2.found() and not lib_glfw.found())",
                "  if platform == 'android'\n    compiler_args += ['-DDXVK_WSI_ANDROID']\n    link_args += ['-landroid', '-ldl', '-Wl,-z,max-page-size=16384']\n  endif\n  if platform != 'android' and (not lib_sdl2.found() and not lib_glfw.found())")
        replace(WORK / "src/wsi/meson.build", "  'wsi_platform.cpp',", "  'wsi_platform.cpp',\n  'wsi_android.cpp',")
        replace(WORK / "src/wsi/meson.build", "if platform != 'windows'", "if platform != 'windows' and platform != 'android'")
        write(WORK / "src/wsi/wsi_android.cpp", (ROOT / "dxvk/wsi_android.cpp").read_bytes())
        replace(WORK / "src/wsi/wsi_platform.h", "  void init();", "#if defined(DXVK_WSI_ANDROID)\n  extern WsiBootstrap AndroidWSI;\n#endif\n\n  void init();")
        replace(WORK / "src/wsi/wsi_platform.cpp", "  static const WsiBootstrap *wsiBootstrap[] = {", "  static const WsiBootstrap *wsiBootstrap[] = {\n#if defined(DXVK_WSI_ANDROID)\n    &AndroidWSI,\n#endif")
        replace(WORK / "src/d3d9/d3d9.sym", "    Direct3DCreate9;", "    Direct3DCreate9;\n    void_dxvk_set_callbacks_v2;\n    void_dxvk_set_vulkan_loader;")
        replace(WORK / "src/vulkan/vulkan_loader.cpp", "namespace dxvk::vk {",
                "#if defined(DXVK_WSI_ANDROID)\nextern \"C\" PFN_vkGetInstanceProcAddr void_dxvk_native_vulkan_loader();\n#endif\n\nnamespace dxvk::vk {")
        replace(WORK / "src/vulkan/vulkan_loader.cpp", "  LibraryLoader::LibraryLoader() {\n",
                "  LibraryLoader::LibraryLoader() {\n#if defined(DXVK_WSI_ANDROID)\n"
                "    if (auto loader = void_dxvk_native_vulkan_loader()) {\n"
                "      m_getInstanceProcAddr = loader;\n      return;\n    }\n#endif\n")
        # textureCompressionBC guarantees the entire BC family, including BC6/7.
        # Android GPUs may support D3D9's BC1-5 individually without that aggregate
        # feature. Keep native CheckDeviceFormat's Vulkan format checks unchanged.
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    enabled.core.features.textureCompressionBC = VK_TRUE;",
                "#if defined(DXVK_WSI_ANDROID)\n"
                "    enabled.core.features.textureCompressionBC = supported.core.features.textureCompressionBC;\n"
                "#else\n    enabled.core.features.textureCompressionBC = VK_TRUE;\n#endif")
        # --- Optional-feature compatibility for drivers without robustness2 ---
        # Every feature below is masked to what the physical device reports, so
        # capable drivers (Adreno/Turnip/PanVK) keep the native path unchanged.
        # Drivers missing them emulate: dummy unbound resources, no clip/cull
        # distance, solid fill, and the single D3D9 viewport.
        mali_compat = args.mali_compat or os.environ.get("DXVK_MALI_COMPAT") == "1"
        if mali_compat:
            print("DXVK: mali-compat requested (feature gating remains per-device at runtime)")
        replace(WORK / "src/dxvk/dxvk_extensions.h",
                "DxvkExt extRobustness2                    = { VK_EXT_ROBUSTNESS_2_EXTENSION_NAME,                       DxvkExtMode::Required };",
                "DxvkExt extRobustness2                    = { VK_EXT_ROBUSTNESS_2_EXTENSION_NAME,                       DxvkExtMode::Optional };")
        replace(WORK / "src/dxvk/dxvk_adapter.cpp",
                "    // Require robustBufferAccess2 since we use the robustness alignment\n"
                "    // info in a number of places, and require null descriptor support\n"
                "    // since we no longer have a fallback for those in the backend\n"
                "    enabledFeatures.extRobustness2.robustBufferAccess2 = VK_TRUE;\n"
                "    enabledFeatures.extRobustness2.robustImageAccess2 = m_deviceFeatures.extRobustness2.robustImageAccess2;\n"
                "    enabledFeatures.extRobustness2.nullDescriptor = VK_TRUE;",
                "    // Robustness2 alignment info is used opportunistically; enable only\n"
                "    // what the driver reports. Without nullDescriptor the context binds\n"
                "    // dummy unbound resources instead (dxvk_context.cpp overlay).\n"
                "    enabledFeatures.extRobustness2.robustBufferAccess2 = m_deviceFeatures.extRobustness2.robustBufferAccess2;\n"
                "    enabledFeatures.extRobustness2.robustImageAccess2 = m_deviceFeatures.extRobustness2.robustImageAccess2;\n"
                "    enabledFeatures.extRobustness2.nullDescriptor = m_deviceFeatures.extRobustness2.nullDescriptor;")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    enabled.core.features.fillModeNonSolid = VK_TRUE;",
                "    enabled.core.features.fillModeNonSolid = supported.core.features.fillModeNonSolid;")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    enabled.core.features.shaderClipDistance = VK_TRUE;",
                "    enabled.core.features.shaderClipDistance = supported.core.features.shaderClipDistance;")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    enabled.core.features.shaderCullDistance = VK_TRUE;",
                "    enabled.core.features.shaderCullDistance = supported.core.features.shaderCullDistance;\n"
                "    enabled.core.features.textureCompressionASTC_LDR = supported.core.features.textureCompressionASTC_LDR;")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    enabled.core.features.multiViewport = VK_TRUE;",
                "    enabled.core.features.multiViewport = supported.core.features.multiViewport;")
        # Clip distance: gate emission in programmable shaders (dxso) ...
        replace(WORK / "src/dxso/dxso_options.h",
                "    bool robustness2Supported;\n",
                "    bool robustness2Supported;\n\n    /// Whether the device reports shaderClipDistance\n    bool clipDistanceSupported;\n")
        replace(WORK / "src/dxso/dxso_options.cpp",
                "    robustness2Supported = devFeatures.extRobustness2.robustBufferAccess2;\n",
                "    robustness2Supported = devFeatures.extRobustness2.robustBufferAccess2;\n\n    clipDistanceSupported = devFeatures.core.features.shaderClipDistance;\n")
        replace(WORK / "src/dxso/dxso_compiler.cpp",
                "  void DxsoCompiler::emitVsInit() {\n    m_module.enableCapability(spv::CapabilityClipDistance);\n",
                "  void DxsoCompiler::emitVsInit() {\n    if (m_moduleInfo.options.clipDistanceSupported)\n      m_module.enableCapability(spv::CapabilityClipDistance);\n")
        replace(WORK / "src/dxso/dxso_compiler.cpp",
                "  void DxsoCompiler::emitVsClipping() {\n    uint32_t clipPlaneCountId",
                "  void DxsoCompiler::emitVsClipping() {\n    if (!m_moduleInfo.options.clipDistanceSupported)\n      return;\n\n    uint32_t clipPlaneCountId")
        # ... and in fixed-function shaders.
        replace(WORK / "src/d3d9/d3d9_fixed_function.cpp",
                "    D3D9FixedFunctionOptions m_options;\n",
                "    D3D9FixedFunctionOptions m_options;\n\n    bool m_clipDistanceSupported = true;\n")
        replace_all(WORK / "src/d3d9/d3d9_fixed_function.cpp",
                "  : m_module(spvVersion(1, 3)), m_options(Options) {",
                "  : m_module(spvVersion(1, 3)), m_options(Options), m_clipDistanceSupported(Device->features().core.features.shaderClipDistance) {",
                2)
        replace(WORK / "src/d3d9/d3d9_fixed_function.cpp",
                "    // VS Caps\n    m_module.enableCapability(spv::CapabilityClipDistance);\n",
                "    // VS Caps\n    if (m_clipDistanceSupported)\n      m_module.enableCapability(spv::CapabilityClipDistance);\n")
        replace(WORK / "src/d3d9/d3d9_fixed_function.cpp",
                "    if (m_vsKey.Data.Contents.VertexClipping)\n      emitVsClipping(vtx);",
                "    if (m_vsKey.Data.Contents.VertexClipping && m_clipDistanceSupported)\n      emitVsClipping(vtx);")
        # Non-solid fill modes become solid fill without the feature.
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    state.polygonMode     = DecodeFillMode(D3DFILLMODE(rs[D3DRS_FILLMODE]));\n",
                "    state.polygonMode     = DecodeFillMode(D3DFILLMODE(rs[D3DRS_FILLMODE]));\n"
                "    if (!m_dxvkDevice->features().core.features.fillModeNonSolid)\n"
                "      state.polygonMode = VK_POLYGON_MODE_FILL;\n")
        # Dummy unbound resources for drivers without nullDescriptor.
        replace(WORK / "src/dxvk/dxvk_unbound.h",
                "    VkSampler samplerHandle();\n    \n  private:",
                "    VkSampler samplerHandle();\n\n"
                "    VkBufferView bufferViewHandle();\n\n"
                "    VkImageView imageViewHandle(VkImageViewType type, bool sampled);\n\n"
                "    VkDescriptorBufferInfo bufferDescriptor();\n    \n  private:")
        replace(WORK / "src/dxvk/dxvk_unbound.h",
                "    Rc<DxvkSampler>         m_sampler;\n    Rc<DxvkBuffer>          m_buffer;\n    \n    Rc<DxvkSampler> createSampler();",
                "    Rc<DxvkSampler>         m_sampler;\n    Rc<DxvkBuffer>          m_buffer;\n"
                "    Rc<DxvkBufferView>      m_bufferView;\n"
                "    Rc<DxvkImage>           m_image1D;\n"
                "    Rc<DxvkImage>           m_image2D;\n"
                "    Rc<DxvkImage>           m_image3D;\n"
                "    Rc<DxvkImageView>       m_viewsSampled[7] = {};\n"
                "    Rc<DxvkImageView>       m_viewsStorage[7] = {};\n"
                "    bool                    m_viewsCreated = false;\n    \n    Rc<DxvkSampler> createSampler();")
        replace(WORK / "src/dxvk/dxvk_unbound.h",
                "    Rc<DxvkBuffer> createBuffer();\n    \n  };",
                "    Rc<DxvkBuffer> createBuffer();\n"
                "    Rc<DxvkBufferView> createBufferView();\n"
                "    Rc<DxvkImage> createDummyImage(VkImageType type, uint32_t layers);\n"
                "    Rc<DxvkImageView> createDummyView(const Rc<DxvkImage>& image, VkFormat format, VkImageViewType type, uint32_t layers);\n"
                "    void ensureDummyViews();\n    \n  };")
        replace(WORK / "src/dxvk/dxvk_unbound.cpp",
                "  Rc<DxvkSampler> DxvkUnboundResources::createSampler() {",
                "  VkBufferView DxvkUnboundResources::bufferViewHandle() {\n"
                "    if (m_bufferView.ptr() == nullptr)\n      m_bufferView = createBufferView();\n"
                "    return m_bufferView->handle();\n  }\n\n\n"
                "  VkDescriptorBufferInfo DxvkUnboundResources::bufferDescriptor() {\n"
                "    VkDescriptorBufferInfo result;\n"
                "    result.buffer = bufferHandle();\n"
                "    result.offset = 0;\n"
                "    result.range  = MaxUniformBufferSize;\n"
                "    return result;\n  }\n\n\n"
                "  VkImageView DxvkUnboundResources::imageViewHandle(VkImageViewType type, bool sampled) {\n"
                "    std::lock_guard lock(m_mutex);\n"
                "    ensureDummyViews();\n"
                "    const Rc<DxvkImageView>* views = sampled ? m_viewsSampled : m_viewsStorage;\n"
                "    uint32_t index = 2;\n"
                "    switch (type) {\n"
                "      case VK_IMAGE_VIEW_TYPE_1D:         index = 0; break;\n"
                "      case VK_IMAGE_VIEW_TYPE_1D_ARRAY:   index = 1; break;\n"
                "      case VK_IMAGE_VIEW_TYPE_2D:         index = 2; break;\n"
                "      case VK_IMAGE_VIEW_TYPE_2D_ARRAY:   index = 3; break;\n"
                "      case VK_IMAGE_VIEW_TYPE_CUBE:       index = 4; break;\n"
                "      case VK_IMAGE_VIEW_TYPE_CUBE_ARRAY: index = 5; break;\n"
                "      case VK_IMAGE_VIEW_TYPE_3D:         index = 6; break;\n"
                "      default:                            index = 2; break;\n"
                "    }\n"
                "    return views[index].ptr() ? views[index]->handle() : VK_NULL_HANDLE;\n  }\n\n\n"
                "  Rc<DxvkBufferView> DxvkUnboundResources::createBufferView() {\n"
                "    if (m_buffer.ptr() == nullptr)\n      (void)bufferHandle();\n"
                "    DxvkBufferViewCreateInfo info;\n"
                "    info.format      = VK_FORMAT_R32_UINT;\n"
                "    info.rangeOffset = 0;\n"
                "    info.rangeLength = MaxUniformBufferSize;\n"
                "    info.usage       = VK_BUFFER_USAGE_UNIFORM_TEXEL_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_TEXEL_BUFFER_BIT;\n"
                "    return m_device->createBufferView(m_buffer, info);\n  }\n\n\n"
                "  Rc<DxvkImage> DxvkUnboundResources::createDummyImage(VkImageType type, uint32_t layers) {\n"
                "    DxvkImageCreateInfo info;\n"
                "    info.type        = type;\n"
                "    info.format      = VK_FORMAT_R32_UINT;\n"
                "    info.flags       = VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT;\n"
                "    info.sampleCount = VK_SAMPLE_COUNT_1_BIT;\n"
                "    info.extent      = { 1, 1, 1 };\n"
                "    info.numLayers   = layers;\n"
                "    info.mipLevels   = 1;\n"
                "    info.usage       = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_STORAGE_BIT;\n"
                "    info.stages      = VK_PIPELINE_STAGE_TRANSFER_BIT | m_device->getShaderPipelineStages();\n"
                "    info.access      = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;\n"
                "    info.layout      = VK_IMAGE_LAYOUT_GENERAL;\n"
                "    info.tiling      = VK_IMAGE_TILING_OPTIMAL;\n"
                "    if (type == VK_IMAGE_TYPE_2D)\n"
                "      info.flags |= VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT;\n"
                "    return m_device->createImage(info, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);\n  }\n\n\n"
                "  Rc<DxvkImageView> DxvkUnboundResources::createDummyView(const Rc<DxvkImage>& image, VkFormat format, VkImageViewType type, uint32_t layers) {\n"
                "    DxvkImageViewCreateInfo info;\n"
                "    info.type      = type;\n"
                "    info.format    = format;\n"
                "    info.usage     = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_STORAGE_BIT;\n"
                "    info.aspect    = VK_IMAGE_ASPECT_COLOR_BIT;\n"
                "    info.minLevel  = 0;\n"
                "    info.numLevels = 1;\n"
                "    info.minLayer  = 0;\n"
                "    info.numLayers = layers;\n"
                "    info.swizzle   = { VK_COMPONENT_SWIZZLE_ZERO, VK_COMPONENT_SWIZZLE_ZERO, VK_COMPONENT_SWIZZLE_ZERO, VK_COMPONENT_SWIZZLE_ZERO };\n"
                "    return m_device->createImageView(image, info);\n  }\n\n\n"
                "  void DxvkUnboundResources::ensureDummyViews() {\n"
                "    if (m_viewsCreated)\n      return;\n"
                "    m_image1D = createDummyImage(VK_IMAGE_TYPE_1D, 1);\n"
                "    m_image2D = createDummyImage(VK_IMAGE_TYPE_2D, 6);\n"
                "    m_image3D = createDummyImage(VK_IMAGE_TYPE_3D, 1);\n"
                "    const Rc<DxvkImage> images[3] = { m_image1D, m_image2D, m_image3D };\n"
                "    const VkImageViewType types[7] = { VK_IMAGE_VIEW_TYPE_1D, VK_IMAGE_VIEW_TYPE_1D_ARRAY, VK_IMAGE_VIEW_TYPE_2D, VK_IMAGE_VIEW_TYPE_2D_ARRAY, VK_IMAGE_VIEW_TYPE_CUBE, VK_IMAGE_VIEW_TYPE_CUBE_ARRAY, VK_IMAGE_VIEW_TYPE_3D };\n"
                "    const uint32_t layers[7] = { 1, 1, 1, 1, 6, 6, 1 };\n"
                "    const uint32_t imageOf[7] = { 0, 0, 1, 1, 1, 1, 2 };\n"
                "    for (uint32_t i = 0; i < 7; i++) {\n"
                "      m_viewsSampled[i] = createDummyView(images[imageOf[i]], VK_FORMAT_R32_SFLOAT, types[i], layers[i]);\n"
                "      m_viewsStorage[i] = createDummyView(images[imageOf[i]], VK_FORMAT_R32_UINT, types[i], layers[i]);\n"
                "    }\n"
                "    m_viewsCreated = true;\n  }\n\n\n"
                "  Rc<DxvkSampler> DxvkUnboundResources::createSampler() {")
        # Context: bind dummies where nullDescriptor is unavailable.
        replace(WORK / "src/dxvk/dxvk_context.cpp",
                "            } else {\n"
                "              descriptorInfo.image.sampler = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageView = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageLayout = VK_IMAGE_LAYOUT_UNDEFINED;\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_STORAGE_IMAGE: {",
                "            } else if (!m_device->features().extRobustness2.nullDescriptor) {\n"
                "              descriptorInfo.image.sampler = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageView = m_common->dummyResources().imageViewHandle(binding.viewType, true);\n"
                "              descriptorInfo.image.imageLayout = VK_IMAGE_LAYOUT_GENERAL;\n"
                "            } else {\n"
                "              descriptorInfo.image.sampler = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageView = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageLayout = VK_IMAGE_LAYOUT_UNDEFINED;\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_STORAGE_IMAGE: {")
        replace(WORK / "src/dxvk/dxvk_context.cpp",
                "            } else {\n"
                "              descriptorInfo.image.sampler = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageView = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageLayout = VK_IMAGE_LAYOUT_UNDEFINED;\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER: {",
                "            } else if (!m_device->features().extRobustness2.nullDescriptor) {\n"
                "              descriptorInfo.image.sampler = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageView = m_common->dummyResources().imageViewHandle(binding.viewType, false);\n"
                "              descriptorInfo.image.imageLayout = VK_IMAGE_LAYOUT_GENERAL;\n"
                "            } else {\n"
                "              descriptorInfo.image.sampler = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageView = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageLayout = VK_IMAGE_LAYOUT_UNDEFINED;\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER: {")
        replace(WORK / "src/dxvk/dxvk_context.cpp",
                "            } else {\n"
                "              descriptorInfo.image.sampler = m_common->dummyResources().samplerHandle();\n"
                "              descriptorInfo.image.imageView = VK_NULL_HANDLE;\n"
                "              descriptorInfo.image.imageLayout = VK_IMAGE_LAYOUT_UNDEFINED;\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER: {",
                "            } else {\n"
                "              descriptorInfo.image.sampler = m_common->dummyResources().samplerHandle();\n"
                "              descriptorInfo.image.imageView = m_device->features().extRobustness2.nullDescriptor ? VK_NULL_HANDLE : m_common->dummyResources().imageViewHandle(binding.viewType, true);\n"
                "              descriptorInfo.image.imageLayout = m_device->features().extRobustness2.nullDescriptor ? VK_IMAGE_LAYOUT_UNDEFINED : VK_IMAGE_LAYOUT_GENERAL;\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER: {")
        replace(WORK / "src/dxvk/dxvk_context.cpp",
                "            } else {\n"
                "              descriptorInfo.texelBuffer = VK_NULL_HANDLE;\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_STORAGE_TEXEL_BUFFER: {",
                "            } else {\n"
                "              descriptorInfo.texelBuffer = m_device->features().extRobustness2.nullDescriptor ? VK_NULL_HANDLE : m_common->dummyResources().bufferViewHandle();\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_STORAGE_TEXEL_BUFFER: {")
        replace(WORK / "src/dxvk/dxvk_context.cpp",
                "            } else {\n"
                "              descriptorInfo.texelBuffer = VK_NULL_HANDLE;\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER: {",
                "            } else {\n"
                "              descriptorInfo.texelBuffer = m_device->features().extRobustness2.nullDescriptor ? VK_NULL_HANDLE : m_common->dummyResources().bufferViewHandle();\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER: {")
        replace(WORK / "src/dxvk/dxvk_context.cpp",
                "            } else {\n"
                "              descriptorInfo.buffer.buffer = VK_NULL_HANDLE;\n"
                "              descriptorInfo.buffer.offset = 0;\n"
                "              descriptorInfo.buffer.range = VK_WHOLE_SIZE;\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_STORAGE_BUFFER: {",
                "            } else if (!m_device->features().extRobustness2.nullDescriptor) {\n"
                "              descriptorInfo.buffer = m_common->dummyResources().bufferDescriptor();\n"
                "            } else {\n"
                "              descriptorInfo.buffer.buffer = VK_NULL_HANDLE;\n"
                "              descriptorInfo.buffer.offset = 0;\n"
                "              descriptorInfo.buffer.range = VK_WHOLE_SIZE;\n"
                "            }\n"
                "          } break;\n\n"
                "          case VK_DESCRIPTOR_TYPE_STORAGE_BUFFER: {")
        replace(WORK / "src/dxvk/dxvk_context.cpp",
                "            } else {\n"
                "              descriptorInfo.buffer.buffer = VK_NULL_HANDLE;\n"
                "              descriptorInfo.buffer.offset = 0;\n"
                "              descriptorInfo.buffer.range = VK_WHOLE_SIZE;\n"
                "            }\n"
                "          } break;\n\n"
                "          default:",
                "            } else if (!m_device->features().extRobustness2.nullDescriptor) {\n"
                "              descriptorInfo.buffer = m_common->dummyResources().bufferDescriptor();\n"
                "            } else {\n"
                "              descriptorInfo.buffer.buffer = VK_NULL_HANDLE;\n"
                "              descriptorInfo.buffer.offset = 0;\n"
                "              descriptorInfo.buffer.range = VK_WHOLE_SIZE;\n"
                "            }\n"
                "          } break;\n\n"
                "          default:")
        replace(WORK / "src/dxvk/dxvk_context.cpp",
                "      } else {\n"
                "        buffers[i] = VK_NULL_HANDLE;\n"
                "        offsets[i] = 0;\n"
                "        lengths[i] = 0;\n"
                "        strides[i] = 0;\n"
                "      }",
                "      } else if (!m_device->features().extRobustness2.nullDescriptor) {\n"
                "        auto dummy = m_common->dummyResources().bufferDescriptor();\n"
                "        buffers[i] = dummy.buffer;\n"
                "        offsets[i] = dummy.offset;\n"
                "        lengths[i] = dummy.range;\n"
                "        strides[i] = 0;\n"
                "      } else {\n"
                "        buffers[i] = VK_NULL_HANDLE;\n"
                "        offsets[i] = 0;\n"
                "        lengths[i] = 0;\n"
                "        strides[i] = 0;\n"
                "      }")
        # Feature-use trace (VOID_FEATURE_TRACE=1): counts what the game asks for.
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "#include \"d3d9_device.h\"\n",
                "#include \"d3d9_device.h\"\n\n#include \"../util/util_env.h\"\n#include <atomic>\n")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "namespace dxvk {\n\n  D3D9DeviceEx::D3D9DeviceEx(",
                "namespace dxvk {\n\n"
                "  namespace {\n"
                "    struct FeatureTrace {\n"
                "      std::atomic<uint64_t> fillNonSolid = {0};\n"
                "      std::atomic<uint64_t> clipEnable = {0};\n"
                "      std::atomic<uint64_t> clipPlaneSet = {0};\n"
                "      std::atomic<uint64_t> fvf = {0};\n"
                "      std::atomic<uint64_t> nullTexture = {0};\n"
                "      std::atomic<uint64_t> createDxt1 = {0};\n"
                "      std::atomic<uint64_t> createDxt3 = {0};\n"
                "      std::atomic<uint64_t> createDxt5 = {0};\n"
                "      std::atomic<uint64_t> createOther = {0};\n"
                "      std::atomic<uint64_t> createDynamic = {0};\n"
                "      std::atomic<uint64_t> createRT = {0};\n"
                "      bool enabled = false;\n"
                "      FeatureTrace() { enabled = env::getEnvVar(\"VOID_FEATURE_TRACE\") == \"1\"; }\n"
                "    };\n"
                "    FeatureTrace& featureTrace() { static FeatureTrace trace; return trace; }\n"
                "    void traceCreateTexture(D3DFORMAT format, DWORD usage) {\n"
                "      auto& t = featureTrace();\n"
                "      if (!t.enabled) return;\n"
                "      switch (format) {\n"
                "        case D3DFMT_DXT1: case D3DFMT_DXT2: t.createDxt1++; break;\n"
                "        case D3DFMT_DXT3: t.createDxt3++; break;\n"
                "        case D3DFMT_DXT4: case D3DFMT_DXT5: t.createDxt5++; break;\n"
                "        default: t.createOther++; break;\n"
                "      }\n"
                "      if (usage & D3DUSAGE_DYNAMIC) t.createDynamic++;\n"
                "      if (usage & D3DUSAGE_RENDERTARGET) t.createRT++;\n"
                "    }\n"
                "    void traceSummary() {\n"
                "      auto& t = featureTrace();\n"
                "      if (!t.enabled) return;\n"
                "      Logger::info(str::format(\"VOID_FEATURE_TRACE fillNonSolid=\", t.fillNonSolid.load(), \" clipEnable=\", t.clipEnable.load(), \" clipPlaneSet=\", t.clipPlaneSet.load(), \" fvf=\", t.fvf.load(), \" nullTexture=\", t.nullTexture.load(), \" createDxt1=\", t.createDxt1.load(), \" createDxt3=\", t.createDxt3.load(), \" createDxt5=\", t.createDxt5.load(), \" createOther=\", t.createOther.load(), \" createDynamic=\", t.createDynamic.load(), \" createRT=\", t.createRT.load()));\n"
                "    }\n"
                "  }\n\n"
                "  D3D9DeviceEx::D3D9DeviceEx(")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    if (this_thread::isInModuleDetachment())\n      return;\n",
                "    if (this_thread::isInModuleDetachment())\n      return;\n\n    traceSummary();\n")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    desc.IsLockable         = Pool != D3DPOOL_DEFAULT\n"
                "                            || (Usage & D3DUSAGE_DYNAMIC)\n"
                "                            || IsVendorFormat(EnumerateFormat(Format));\n\n"
                "    if (FAILED(D3D9CommonTexture::NormalizeTextureProperties(this, D3DRTYPE_TEXTURE, &desc)))",
                "    desc.IsLockable         = Pool != D3DPOOL_DEFAULT\n"
                "                            || (Usage & D3DUSAGE_DYNAMIC)\n"
                "                            || IsVendorFormat(EnumerateFormat(Format));\n\n"
                "    traceCreateTexture(Format, Usage);\n\n"
                "    if (FAILED(D3D9CommonTexture::NormalizeTextureProperties(this, D3DRTYPE_TEXTURE, &desc)))")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    if (FAILED(D3D9CommonTexture::NormalizeTextureProperties(this, D3DRTYPE_CUBETEXTURE, &desc)))",
                "    traceCreateTexture(Format, Usage);\n\n"
                "    if (FAILED(D3D9CommonTexture::NormalizeTextureProperties(this, D3DRTYPE_CUBETEXTURE, &desc)))")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    auto& states = m_state.renderStates;\n    DWORD old = states[State];\n",
                "    auto& states = m_state.renderStates;\n    DWORD old = states[State];\n\n"
                "    if (featureTrace().enabled) {\n"
                "      if (State == D3DRS_FILLMODE && Value != D3DFILL_SOLID) featureTrace().fillNonSolid++;\n"
                "      if (State == D3DRS_CLIPPLANEENABLE && Value != 0) featureTrace().clipEnable++;\n"
                "    }\n")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    if (unlikely(ShouldRecord()))\n      return m_recorder->SetClipPlane(Index, pPlane);\n",
                "    if (featureTrace().enabled) featureTrace().clipPlaneSet++;\n\n"
                "    if (unlikely(ShouldRecord()))\n      return m_recorder->SetClipPlane(Index, pPlane);\n")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    if (FVF == 0)\n      return D3D_OK;\n\n    D3D9VertexDecl* decl = nullptr;",
                "    if (FVF == 0)\n      return D3D_OK;\n\n"
                "    if (featureTrace().enabled) featureTrace().fvf++;\n\n"
                "    D3D9VertexDecl* decl = nullptr;")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    return SetStateTexture(stateSampler, pTexture);",
                "    if (featureTrace().enabled && !pTexture) featureTrace().nullTexture++;\n\n"
                "    return SetStateTexture(stateSampler, pTexture);")
        # --- Virtualized DXT textures for BC-less drivers ---
        # The guest still sees and fills BC staging; the VkImage is RGBA8
        # (or a native compressed block format) and upload converts.
        write(WORK / "src/d3d9/d3d9_virtual_dxt.inc", (ROOT / "dxvk/virtual_dxt.inc").read_bytes())
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "#include <atomic>\n",
                "#include <atomic>\n#include \"d3d9_virtual_dxt.inc\"\n")
        replace(WORK / "src/d3d9/d3d9_common_texture.h",
                "    const D3D9_VK_FORMAT_MAPPING& GetFormatMapping() const {\n      return m_mapping;\n    }\n",
                "    const D3D9_VK_FORMAT_MAPPING& GetFormatMapping() const {\n      return m_mapping;\n    }\n\n"
                "    bool IsVirtualDxt() const { return m_virtualFormat != VK_FORMAT_UNDEFINED; }\n\n"
                "    VkFormat GetVirtualFormat() const { return m_virtualFormat; }\n")
        replace(WORK / "src/d3d9/d3d9_common_texture.h",
                "    D3D9_VK_FORMAT_MAPPING        m_mapping;\n",
                "    D3D9_VK_FORMAT_MAPPING        m_mapping;\n"
                "    VkFormat                      m_virtualFormat = VK_FORMAT_UNDEFINED;\n"
                "    VkFormat                      m_virtualSrgbFormat = VK_FORMAT_UNDEFINED;\n"
                "    VkFormat                      m_virtualFormats[2] = { VK_FORMAT_UNDEFINED, VK_FORMAT_UNDEFINED };\n")
        replace(WORK / "src/d3d9/d3d9_common_texture.cpp",
                "#include \"d3d9_common_texture.h\"\n",
                "#include \"d3d9_common_texture.h\"\n\n#include \"../util/util_env.h\"\n")
        replace(WORK / "src/d3d9/d3d9_common_texture.cpp",
                "    m_supportsFetch4 = DetermineFetch4Compatibility();\n",
                "    m_supportsFetch4 = DetermineFetch4Compatibility();\n\n"
                "    // BC-less driver: store DXT textures uncompressed instead.\n"
                "    if ((m_desc.Format == D3D9Format::DXT1 || m_desc.Format == D3D9Format::DXT2\n"
                "      || m_desc.Format == D3D9Format::DXT3 || m_desc.Format == D3D9Format::DXT4\n"
                "      || m_desc.Format == D3D9Format::DXT5)\n"
                "        && (ResourceType == D3DRTYPE_TEXTURE || ResourceType == D3DRTYPE_CUBETEXTURE)\n"
                "        && !(m_desc.Usage & (D3DUSAGE_RENDERTARGET | D3DUSAGE_DEPTHSTENCIL | D3DUSAGE_AUTOGENMIPMAP | D3DUSAGE_DYNAMIC))\n"
                "        && m_desc.Pool != D3DPOOL_SYSTEMMEM && m_desc.Pool != D3DPOOL_SCRATCH) {\n"
                "      static const bool virtualDxtEnabled = env::getEnvVar(\"VOID_DXVK_VIRTUAL_DXT\") != \"0\";\n"
                "      static const bool astcDxtEnabled = env::getEnvVar(\"VOID_DXVK_ASTC_DXT\") != \"0\";\n"
                "      const auto bcFeatures = pDevice->GetDXVKDevice()->getFormatFeatures(m_mapping.FormatColor);\n"
                "      if (virtualDxtEnabled && !(bcFeatures.optimal & VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT)) {\n"
                "        const auto astcFeatures = pDevice->GetDXVKDevice()->getFormatFeatures(VK_FORMAT_ASTC_6x6_UNORM_BLOCK);\n"
                "        if (astcDxtEnabled && (astcFeatures.optimal & VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT)) {\n"
                "          m_virtualFormat = VK_FORMAT_ASTC_6x6_UNORM_BLOCK;\n"
                "          m_virtualSrgbFormat = VK_FORMAT_ASTC_6x6_SRGB_BLOCK;\n"
                "        } else {\n"
                "          m_virtualFormat = VK_FORMAT_R8G8B8A8_UNORM;\n"
                "          m_virtualSrgbFormat = VK_FORMAT_R8G8B8A8_SRGB;\n"
                "        }\n"
                "        m_virtualFormats[0] = m_virtualFormat;\n"
                "        m_virtualFormats[1] = m_virtualSrgbFormat;\n"
                "      }\n"
                "    }\n")
        replace(WORK / "src/d3d9/d3d9_common_texture.cpp",
                "    imageInfo.format          = m_mapping.ConversionFormatInfo.FormatColor != VK_FORMAT_UNDEFINED\n"
                "                              ? m_mapping.ConversionFormatInfo.FormatColor\n"
                "                              : m_mapping.FormatColor;\n",
                "    imageInfo.format          = m_virtualFormat != VK_FORMAT_UNDEFINED\n"
                "                              ? m_virtualFormat\n"
                "                              : (m_mapping.ConversionFormatInfo.FormatColor != VK_FORMAT_UNDEFINED\n"
                "                              ? m_mapping.ConversionFormatInfo.FormatColor\n"
                "                              : m_mapping.FormatColor);\n")
        replace(WORK / "src/d3d9/d3d9_common_texture.cpp",
                "      imageInfo.viewFormats     = m_mapping.Formats;\n",
                "      imageInfo.viewFormats     = m_virtualFormat != VK_FORMAT_UNDEFINED ? m_virtualFormats : m_mapping.Formats;\n")
        replace(WORK / "src/d3d9/d3d9_common_texture.cpp",
                "    viewInfo.format    = m_mapping.ConversionFormatInfo.FormatColor != VK_FORMAT_UNDEFINED\n"
                "                       ? PickSRGB(m_mapping.ConversionFormatInfo.FormatColor, m_mapping.ConversionFormatInfo.FormatSrgb, Srgb)\n"
                "                       : PickSRGB(m_mapping.FormatColor, m_mapping.FormatSrgb, Srgb);\n",
                "    viewInfo.format    = m_virtualFormat != VK_FORMAT_UNDEFINED\n"
                "                       ? PickSRGB(m_virtualFormat, m_virtualSrgbFormat, Srgb)\n"
                "                       : (m_mapping.ConversionFormatInfo.FormatColor != VK_FORMAT_UNDEFINED\n"
                "                       ? PickSRGB(m_mapping.ConversionFormatInfo.FormatColor, m_mapping.ConversionFormatInfo.FormatSrgb, Srgb)\n"
                "                       : PickSRGB(m_mapping.FormatColor, m_mapping.FormatSrgb, Srgb));\n")
        replace(WORK / "src/d3d9/d3d9_adapter.cpp",
                "    // Let's actually ask Vulkan now that we got some quirks out the way!\n",
                "    // Virtualized DXT on BC-less drivers is stored uncompressed (or as\n"
                "    // native blocks), so plain DXT textures are reportable there.\n"
                "    if ((CheckFormat == D3D9Format::DXT1 || CheckFormat == D3D9Format::DXT2\n"
                "      || CheckFormat == D3D9Format::DXT3 || CheckFormat == D3D9Format::DXT4\n"
                "      || CheckFormat == D3D9Format::DXT5)\n"
                "        && (RType == D3DRTYPE_TEXTURE || RType == D3DRTYPE_CUBETEXTURE)\n"
                "        && !(Usage & (D3DUSAGE_RENDERTARGET | D3DUSAGE_DEPTHSTENCIL | D3DUSAGE_AUTOGENMIPMAP | D3DUSAGE_DYNAMIC))) {\n"
                "      const auto bcFeatures = m_adapter->getFormatFeatures(mapping.FormatColor);\n"
                "      if (!(bcFeatures.optimal & VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT))\n"
                "        return D3D_OK;\n"
                "    }\n\n"
                "    // Let's actually ask Vulkan now that we got some quirks out the way!\n")
        # Format-info rows for ASTC blocks (used by the sidecar upload path).
        replace(WORK / "src/dxvk/dxvk_format.h",
                "constexpr size_t DxvkFormatCount = 155;",
                "constexpr size_t DxvkFormatCount = 183;")
        astc_entries = []
        for bw, bh in [(4,4),(5,4),(5,5),(6,5),(6,6),(8,5),(8,6),(8,8),(10,5),(10,6),(10,8),(10,10),(12,10),(12,12)]:
            for srgb in (False, True):
                flags = "DxvkFormatFlags(\n        DxvkFormatFlag::BlockCompressed,\n        DxvkFormatFlag::ColorSpaceSrgb)" if srgb else "DxvkFormatFlag::BlockCompressed"
                astc_entries.append("    { 16, RGBA, VK_IMAGE_ASPECT_COLOR_BIT,\n      " + flags + ",\n      VkExtent3D { " + str(bw) + ", " + str(bh) + ", 1 } },")
        astc_tail = "\n".join(astc_entries) + "\n"
        replace(WORK / "src/dxvk/dxvk_format.cpp",
                "    // VK_FORMAT_A8_UNORM_KHR\n    { 1, A, VK_IMAGE_ASPECT_COLOR_BIT },\n  }};",
                "    // VK_FORMAT_A8_UNORM_KHR\n    { 1, A, VK_IMAGE_ASPECT_COLOR_BIT },\n\n    // VK_FORMAT_ASTC_4x4_UNORM_BLOCK .. VK_FORMAT_ASTC_12x12_SRGB_BLOCK\n" + astc_tail + "  }};")
        replace(WORK / "src/dxvk/dxvk_format.cpp",
                "const std::array<std::pair<VkFormat, VkFormat>, 5> g_formatGroups = {{",
                "const std::array<std::pair<VkFormat, VkFormat>, 6> g_formatGroups = {{")
        replace(WORK / "src/dxvk/dxvk_format.cpp",
                "    { VK_FORMAT_A1B5G5R5_UNORM_PACK16_KHR,  VK_FORMAT_A8_UNORM_KHR              },\n  }};",
                "    { VK_FORMAT_A1B5G5R5_UNORM_PACK16_KHR,  VK_FORMAT_A8_UNORM_KHR              },\n"
                "    { VK_FORMAT_ASTC_4x4_UNORM_BLOCK,     VK_FORMAT_ASTC_12x12_SRGB_BLOCK     },\n  }};")
        # Upload conversion for virtualized textures.
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "      std::atomic<uint64_t> createRT = {0};\n",
                "      std::atomic<uint64_t> createRT = {0};\n"
                "      std::atomic<uint64_t> virtualRgba = {0};\n"
                "      std::atomic<uint64_t> virtualAstc = {0};\n")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "if (likely(convertFormat.FormatType == D3D9ConversionFormat_None)) {",
                "if (pDestTexture->IsVirtualDxt()) {\n"
                "      const void* mapPtr = MapTexture(pSrcTexture, SrcSubresource);\n"
                "      VkExtent3D srcBlockCountAll = util::computeBlockCount(srcTexLevelExtent, formatInfo->blockSize);\n"
                "      VkDeviceSize srcPitch = align(srcBlockCountAll.width * formatInfo->elementSize, 4);\n"
                "      VkDeviceSize stagingSize = VkDeviceSize(SrcExtent.width) * SrcExtent.height * SrcExtent.depth * 4;\n"
                "      D3D9BufferSlice slice = AllocStagingBuffer(stagingSize);\n"
                "      std::memset(slice.mapPtr, 0, stagingSize);\n"
                "      { int dxtKind = pDestTexture->Desc()->Format == D3D9Format::DXT1 ? 1 : (pDestTexture->Desc()->Format == D3D9Format::DXT3 || pDestTexture->Desc()->Format == D3D9Format::DXT2) ? 3 : 5;\n"
                "        decodeVirtualDxtRegion(dxtKind, reinterpret_cast<const uint8_t*>(mapPtr), uint32_t(srcPitch), SrcOffset.x, SrcOffset.y, SrcExtent.width, SrcExtent.height, reinterpret_cast<uint8_t*>(slice.mapPtr)); }\n"
                "      if (featureTrace().enabled) featureTrace().virtualRgba++;\n"
                "      EmitCs([\n"
                "        cSrcSlice       = slice.slice,\n"
                "        cDstImage       = image,\n"
                "        cDstLayers      = dstLayers,\n"
                "        cDstLevelExtent = SrcExtent,\n"
                "        cOffset         = DestOffset\n"
                "      ] (DxvkContext* ctx) {\n"
                "        ctx->copyBufferToImage(\n"
                "          cDstImage,  cDstLayers,\n"
                "          cOffset, cDstLevelExtent,\n"
                "          cSrcSlice.buffer(), cSrcSlice.offset(),\n"
                "          1, 1);\n"
                "      });\n"
                "      TrackTextureMappingBufferSequenceNumber(pSrcTexture, SrcSubresource);\n"
                "    } else if (likely(convertFormat.FormatType == D3D9ConversionFormat_None)) {")
        # --- ASTC sidecar upload for virtualized DXT textures ---
        # First whole-level upload decides: sidecar hit promotes the image to
        # the native ASTC block format, miss keeps the RGBA8 decode path.
        replace(WORK / "src/d3d9/d3d9.sym",
                "    void_dxvk_set_callbacks_v2;\n",
                "    void_dxvk_set_callbacks_v2;\n    void_dxvk_set_callbacks_v3;\n")
        replace(WORK / "src/d3d9/d3d9_common_texture.h",
                "    VkFormat GetVirtualFormat() const { return m_virtualFormat; }\n",
                "    VkFormat GetVirtualFormat() const { return m_virtualFormat; }\n\n"
                "    bool IsVirtualAstc() const { return m_virtualFormat >= VK_FORMAT_ASTC_4x4_UNORM_BLOCK && m_virtualFormat <= VK_FORMAT_ASTC_12x12_SRGB_BLOCK; }\n\n"
                "    bool VirtualDecided() const { return m_virtualDecided; }\n\n"
                "    void SetVirtualDecided() { m_virtualDecided = true; }\n\n"
                "    bool VirtualAnyUpload() const { return m_virtualAnyUpload; }\n\n"
                "    void MarkVirtualUploaded() { m_virtualAnyUpload = true; }\n\n"
                "    uint32_t VirtualAstcMips() const { return m_virtualAstcMips; }\n\n"
                "    void SetVirtualAstcMips(uint32_t n) { m_virtualAstcMips = n; }\n\n"
                "    bool PromoteVirtualAstc(VkFormat format, VkFormat srgbFormat);\n")
        replace(WORK / "src/d3d9/d3d9_common_texture.h",
                "    VkFormat                      m_virtualFormats[2] = { VK_FORMAT_UNDEFINED, VK_FORMAT_UNDEFINED };\n",
                "    VkFormat                      m_virtualFormats[2] = { VK_FORMAT_UNDEFINED, VK_FORMAT_UNDEFINED };\n"
                "    bool                          m_virtualDecided = false;\n"
                "    bool                          m_virtualAnyUpload = false;\n"
                "    uint32_t                      m_virtualAstcMips = 0;\n")
        replace(WORK / "src/d3d9/d3d9_common_texture.cpp",
                "  Rc<DxvkImage> D3D9CommonTexture::CreateResolveImage() const {",
                "  bool D3D9CommonTexture::PromoteVirtualAstc(VkFormat format, VkFormat srgbFormat) {\n"
                "    if (m_virtualFormat == format && m_virtualSrgbFormat == srgbFormat) {\n"
                "      m_sampleView = {};\n"
                "      if (m_image != nullptr && (m_image->info().usage & VK_IMAGE_USAGE_SAMPLED_BIT) != 0)\n"
                "        CreateSampleView(0);\n"
                "      return true;\n"
                "    }\n"
                "    const VkFormat oldFormat = m_virtualFormat;\n"
                "    const VkFormat oldSrgb = m_virtualSrgbFormat;\n"
                "    m_virtualFormat = format;\n"
                "    m_virtualSrgbFormat = srgbFormat;\n"
                "    m_virtualFormats[0] = format;\n"
                "    m_virtualFormats[1] = srgbFormat;\n"
                "    Rc<DxvkImage> newImage;\n"
                "    try {\n"
                "      newImage = CreatePrimaryImage(m_type, false, nullptr);\n"
                "    } catch (const DxvkError&) {\n"
                "      m_virtualFormat = oldFormat;\n"
                "      m_virtualSrgbFormat = oldSrgb;\n"
                "      m_virtualFormats[0] = oldFormat;\n"
                "      m_virtualFormats[1] = oldSrgb;\n"
                "      return false;\n"
                "    }\n"
                "    if (!IsManaged()) {\n"
                "      m_device->ChangeReportedMemory(m_size);\n"
                "      m_size = newImage->memory().length();\n"
                "      m_device->ChangeReportedMemory(-m_size);\n"
                "    }\n"
                "    m_image = newImage;\n"
                "    m_sampleView = {};\n"
                "    if ((m_image->info().usage & VK_IMAGE_USAGE_SAMPLED_BIT) != 0)\n"
                "      CreateSampleView(0);\n"
                "    return true;\n"
                "  }\n\n\n"
                "  Rc<DxvkImage> D3D9CommonTexture::CreateResolveImage() const {")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "      std::atomic<uint64_t> virtualAstc = {0};\n",
                "      std::atomic<uint64_t> virtualAstc = {0};\n"
                "      std::atomic<uint64_t> astcDropped = {0};\n")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    void traceCreateTexture(D3DFORMAT format, DWORD usage) {\n",
                "    void traceSummary();\n"
                "    void traceCreateTexture(D3DFORMAT format, DWORD usage) {\n")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "      if (usage & D3DUSAGE_RENDERTARGET) t.createRT++;\n",
                "      if (usage & D3DUSAGE_RENDERTARGET) t.createRT++;\n"
                "      if (((t.createDxt1.load() + t.createDxt3.load() + t.createDxt5.load() + t.createOther.load()) % 2000) == 0)\n"
                "        traceSummary();\n")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "\" createRT=\", t.createRT.load()));\n",
                "\" createRT=\", t.createRT.load(), \" virtualRgba=\", t.virtualRgba.load(), \" virtualAstc=\", t.virtualAstc.load(), \" astcDropped=\", t.astcDropped.load()));\n")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "    if (srcFirstMipExtent != dstFirstMipExtent)\n      return D3DERR_INVALIDCALL;\n\n    for (uint32_t a = 0; a < arraySlices; a++) {",
                "    if (srcFirstMipExtent != dstFirstMipExtent)\n      return D3DERR_INVALIDCALL;\n\n"
                "    // Streaming update of a whole texture: preflight mip 0 against the sidecar;\n"
                "    // promote to ASTC using the matching mip prefix (avoids falling back to 8x\n"
                "    // RGBA8 just because a small tail mip collided with 4x4 or missed).\n"
                "    if (dstTexInfo->IsVirtualDxt() && !dstTexInfo->VirtualDecided() && !dstTexInfo->VirtualAnyUpload()\n"
                "        && env::getEnvVar(\"VOID_DXVK_ASTC_DXT\") != \"0\" && srcMipOffset == 0) {\n"
                "      const D3DBOX& box = srcTexInfo->GetDirtyBox(0);\n"
                "      const bool wholeTex = box.Left == 0 && box.Top == 0 && box.Front == 0\n"
                "        && box.Right == int32_t(srcFirstMipExtent.width) && box.Bottom == int32_t(srcFirstMipExtent.height)\n"
                "        && box.Back == int32_t(srcFirstMipExtent.depth);\n"
                "      if (wholeTex) {\n"
                "        dstTexInfo->SetVirtualDecided();\n"
                "        bool ok0 = true;\n"
                "        VkFormat fmt = VK_FORMAT_UNDEFINED;\n"
                "        VkFormat srgbFmt = VK_FORMAT_UNDEFINED;\n"
                "        for (uint32_t a = 0; a < arraySlices && ok0; a++) {\n"
                "          uint32_t sub = srcTexInfo->CalcSubresource(a, 0);\n"
                "          const void* data = MapTexture(srcTexInfo, sub);\n"
                "          VoidDxvkTextureHit hit = { };\n"
                "          if (!void_dxvk_native_texture_lookup(uint32_t(dstTexInfo->Desc()->Format), dstFirstMipExtent.width, dstFirstMipExtent.height, reinterpret_cast<const uint8_t*>(data), uint32_t(srcTexInfo->GetMipSize(sub)), &hit))\n"
                "            ok0 = false;\n"
                "          else if (fmt == VK_FORMAT_UNDEFINED) { fmt = VkFormat(hit.vkFormat); srgbFmt = VkFormat(hit.vkFormatSrgb); }\n"
                "          else if (VkFormat(hit.vkFormat) != fmt)\n"
                "            ok0 = false;\n"
                "        }\n"
                "        if (ok0 && fmt != VK_FORMAT_UNDEFINED) {\n"
                "          uint32_t prefix = 1;\n"
                "          for (uint32_t mip = 1; mip < mipLevels; mip++) {\n"
                "            VkExtent3D ext = util::computeMipLevelExtent(dstFirstMipExtent, mip);\n"
                "            if (ext.width < 8 || ext.height < 8)\n"
                "              break;\n"
                "            bool mipOk = true;\n"
                "            for (uint32_t a = 0; a < arraySlices && mipOk; a++) {\n"
                "              uint32_t sub = srcTexInfo->CalcSubresource(a, mip);\n"
                "              const void* data = MapTexture(srcTexInfo, sub);\n"
                "              VoidDxvkTextureHit hit = { };\n"
                "              if (!void_dxvk_native_texture_lookup(uint32_t(dstTexInfo->Desc()->Format), ext.width, ext.height, reinterpret_cast<const uint8_t*>(data), uint32_t(srcTexInfo->GetMipSize(sub)), &hit) || VkFormat(hit.vkFormat) != fmt)\n"
                "                mipOk = false;\n"
                "            }\n"
                "            if (!mipOk)\n"
                "              break;\n"
                "            prefix++;\n"
                "          }\n"
                "          dstTexInfo->SetVirtualAstcMips(prefix);\n"
                "          dstTexInfo->PromoteVirtualAstc(fmt, srgbFmt);\n"
                "        } else {\n"
                "          dstTexInfo->SetVirtualAstcMips(0);\n"
                "          dstTexInfo->PromoteVirtualAstc(VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R8G8B8A8_SRGB);\n"
                "        }\n"
                "      }\n"
                "    }\n\n"
                "    for (uint32_t a = 0; a < arraySlices; a++) {")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "if (pDestTexture->IsVirtualDxt()) {\n"
                "      const void* mapPtr = MapTexture(pSrcTexture, SrcSubresource);\n"
                "      VkExtent3D srcBlockCountAll = util::computeBlockCount(srcTexLevelExtent, formatInfo->blockSize);\n"
                "      VkDeviceSize srcPitch = align(srcBlockCountAll.width * formatInfo->elementSize, 4);\n"
                "      VkDeviceSize stagingSize = VkDeviceSize(SrcExtent.width) * SrcExtent.height * SrcExtent.depth * 4;\n"
                "      D3D9BufferSlice slice = AllocStagingBuffer(stagingSize);\n"
                "      std::memset(slice.mapPtr, 0, stagingSize);\n"
                "      { int dxtKind = pDestTexture->Desc()->Format == D3D9Format::DXT1 ? 1 : (pDestTexture->Desc()->Format == D3D9Format::DXT3 || pDestTexture->Desc()->Format == D3D9Format::DXT2) ? 3 : 5;\n"
                "        decodeVirtualDxtRegion(dxtKind, reinterpret_cast<const uint8_t*>(mapPtr), uint32_t(srcPitch), SrcOffset.x, SrcOffset.y, SrcExtent.width, SrcExtent.height, reinterpret_cast<uint8_t*>(slice.mapPtr)); }\n"
                "      if (featureTrace().enabled) featureTrace().virtualRgba++;\n"
                "      EmitCs([\n"
                "        cSrcSlice       = slice.slice,\n"
                "        cDstImage       = image,\n"
                "        cDstLayers      = dstLayers,\n"
                "        cDstLevelExtent = SrcExtent,\n"
                "        cOffset         = DestOffset\n"
                "      ] (DxvkContext* ctx) {\n"
                "        ctx->copyBufferToImage(\n"
                "          cDstImage,  cDstLayers,\n"
                "          cOffset, cDstLevelExtent,\n"
                "          cSrcSlice.buffer(), cSrcSlice.offset(),\n"
                "          1, 1);\n"
                "      });\n"
                "      TrackTextureMappingBufferSequenceNumber(pSrcTexture, SrcSubresource);\n"
                "    } else if (likely(convertFormat.FormatType == D3D9ConversionFormat_None)) {",
                "if (pDestTexture->IsVirtualDxt()) {\n"
                "      const void* mapPtr = MapTexture(pSrcTexture, SrcSubresource);\n"
                "      const bool wholeLevel = SrcOffset.x == 0 && SrcOffset.y == 0 && SrcOffset.z == 0\n"
                "        && DestOffset.x == 0 && DestOffset.y == 0 && DestOffset.z == 0\n"
                "        && SrcExtent.width == srcTexLevelExtent.width && SrcExtent.height == srcTexLevelExtent.height && SrcExtent.depth == srcTexLevelExtent.depth;\n"
                "      static const bool astcDxtEnabled = env::getEnvVar(\"VOID_DXVK_ASTC_DXT\") != \"0\";\n"
                "      bool uploaded = false;\n"
                "      if (!pDestTexture->VirtualDecided() && !pDestTexture->VirtualAnyUpload()) {\n"
                "        pDestTexture->SetVirtualDecided();\n"
                "        VoidDxvkTextureHit hit = { };\n"
                "        if (wholeLevel && astcDxtEnabled && void_dxvk_native_texture_lookup(uint32_t(pDestTexture->Desc()->Format), srcTexLevelExtent.width, srcTexLevelExtent.height, reinterpret_cast<const uint8_t*>(mapPtr), uint32_t(pSrcTexture->GetMipSize(SrcSubresource)), &hit)) {\n"
                "          pDestTexture->PromoteVirtualAstc(VkFormat(hit.vkFormat), VkFormat(hit.vkFormatSrgb));\n"
                "        } else {\n"
                "          pDestTexture->SetVirtualAstcMips(0);\n"
                "          pDestTexture->PromoteVirtualAstc(VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R8G8B8A8_SRGB);\n"
                "        }\n"
                "      }\n"
                "      if (pDestTexture->IsVirtualAstc()) {\n"
                "        if (wholeLevel) {\n"
                "          VoidDxvkTextureHit hit = { };\n"
                "          if (void_dxvk_native_texture_lookup(uint32_t(pDestTexture->Desc()->Format), srcTexLevelExtent.width, srcTexLevelExtent.height, reinterpret_cast<const uint8_t*>(mapPtr), uint32_t(pSrcTexture->GetMipSize(SrcSubresource)), &hit)\n"
                "              && hit.vkFormat == uint32_t(pDestTexture->GetVirtualFormat())) {\n"
                "            D3D9BufferSlice slice = AllocStagingBuffer(hit.size);\n"
                "            std::memcpy(slice.mapPtr, hit.data, hit.size);\n"
                "            EmitCs([\n"
                "              cSrcSlice       = slice.slice,\n"
                "              cDstImage       = pDestTexture->GetImage(),\n"
                "              cDstLayers      = dstLayers,\n"
                "              cDstLevelExtent = SrcExtent,\n"
                "              cOffset         = DestOffset\n"
                "            ] (DxvkContext* ctx) {\n"
                "              ctx->copyBufferToImage(\n"
                "                cDstImage,  cDstLayers,\n"
                "                cOffset, cDstLevelExtent,\n"
                "                cSrcSlice.buffer(), cSrcSlice.offset(),\n"
                "                1, 1);\n"
                "            });\n"
                "            if (featureTrace().enabled) featureTrace().virtualAstc++;\n"
                "          } else if (featureTrace().enabled) featureTrace().astcDropped++;\n"
                "        } else if (featureTrace().enabled) featureTrace().astcDropped++;\n"
                "        uploaded = true;\n"
                "      }\n"
                "      if (!uploaded) {\n"
                "        if (!wholeLevel)\n"
                "          pDestTexture->SetVirtualDecided();\n"
                "        VkExtent3D srcBlockCountAll = util::computeBlockCount(srcTexLevelExtent, formatInfo->blockSize);\n"
                "        VkDeviceSize srcPitch = align(srcBlockCountAll.width * formatInfo->elementSize, 4);\n"
                "        VkDeviceSize stagingSize = VkDeviceSize(SrcExtent.width) * SrcExtent.height * SrcExtent.depth * 4;\n"
                "        D3D9BufferSlice slice = AllocStagingBuffer(stagingSize);\n"
                "        std::memset(slice.mapPtr, 0, stagingSize);\n"
                "        { int dxtKind = pDestTexture->Desc()->Format == D3D9Format::DXT1 ? 1 : (pDestTexture->Desc()->Format == D3D9Format::DXT3 || pDestTexture->Desc()->Format == D3D9Format::DXT2) ? 3 : 5;\n"
                "          decodeVirtualDxtRegion(dxtKind, reinterpret_cast<const uint8_t*>(mapPtr), uint32_t(srcPitch), SrcOffset.x, SrcOffset.y, SrcExtent.width, SrcExtent.height, reinterpret_cast<uint8_t*>(slice.mapPtr)); }\n"
                "        if (featureTrace().enabled) featureTrace().virtualRgba++;\n"
                "        EmitCs([\n"
                "          cSrcSlice       = slice.slice,\n"
                "          cDstImage       = pDestTexture->GetImage(),\n"
                "          cDstLayers      = dstLayers,\n"
                "          cDstLevelExtent = SrcExtent,\n"
                "          cOffset         = DestOffset\n"
                "        ] (DxvkContext* ctx) {\n"
                "          ctx->copyBufferToImage(\n"
                "            cDstImage,  cDstLayers,\n"
                "            cOffset, cDstLevelExtent,\n"
                "            cSrcSlice.buffer(), cSrcSlice.offset(),\n"
                "            1, 1);\n"
                "        });\n"
                "        pDestTexture->MarkVirtualUploaded();\n"
                "      }\n"
                "      TrackTextureMappingBufferSequenceNumber(pSrcTexture, SrcSubresource);\n"
                "    } else if (likely(convertFormat.FormatType == D3D9ConversionFormat_None)) {")
        # ASTC images only carry levels at/above the sidecar cutoff; clamp
        # sample views to that prefix so tail levels are never sampled.
        replace(WORK / "src/d3d9/d3d9_common_texture.cpp",
                "    viewInfo.numLevels = m_desc.MipLevels - Lod;\n",
                "    viewInfo.numLevels = m_desc.MipLevels - Lod;\n"
                "    if (IsVirtualAstc()) {\n"
                "      uint32_t uploadedLevels = 0;\n"
                "      while (Lod + uploadedLevels < m_desc.MipLevels) {\n"
                "        VkExtent3D ext = util::computeMipLevelExtent(GetExtent(), Lod + uploadedLevels);\n"
                "        if (ext.width < 8 || ext.height < 8)\n"
                "          break;\n"
                "        uploadedLevels++;\n"
                "      }\n"
                "      if (uploadedLevels > 0)\n"
                "        viewInfo.numLevels = std::min(viewInfo.numLevels, uploadedLevels);\n"
                "      if (m_virtualAstcMips > 0) {\n"
                "        uint32_t avail = m_virtualAstcMips > Lod ? (m_virtualAstcMips - Lod) : 1u;\n"
                "        viewInfo.numLevels = std::min(viewInfo.numLevels, avail);\n"
                "      }\n"
                "    }\n")
        # Make the feature trace visible in logcat on Android.
        replace(WORK / "meson.build",
                "link_args += ['-landroid', '-ldl', '-Wl,-z,max-page-size=16384']",
                "link_args += ['-landroid', '-llog', '-ldl', '-Wl,-z,max-page-size=16384']")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "#include \"d3d9_virtual_dxt.inc\"\n",
                "#include \"d3d9_virtual_dxt.inc\"\n#include <android/log.h>\n")
        replace(WORK / "src/d3d9/d3d9_device.cpp",
                "      Logger::info(str::format(\"VOID_FEATURE_TRACE fillNonSolid=\", t.fillNonSolid.load(),",
                "      __android_log_print(ANDROID_LOG_INFO, \"ArkhamTrace\", \"VOID_FEATURE_TRACE fillNonSolid=%llu clipEnable=%llu clipPlaneSet=%llu fvf=%llu nullTexture=%llu createDxt1=%llu createDxt3=%llu createDxt5=%llu createOther=%llu createDynamic=%llu createRT=%llu virtualRgba=%llu virtualAstc=%llu astcDropped=%llu\", (unsigned long long)t.fillNonSolid.load(), (unsigned long long)t.clipEnable.load(), (unsigned long long)t.clipPlaneSet.load(), (unsigned long long)t.fvf.load(), (unsigned long long)t.nullTexture.load(), (unsigned long long)t.createDxt1.load(), (unsigned long long)t.createDxt3.load(), (unsigned long long)t.createDxt5.load(), (unsigned long long)t.createOther.load(), (unsigned long long)t.createDynamic.load(), (unsigned long long)t.createRT.load(), (unsigned long long)t.virtualRgba.load(), (unsigned long long)t.virtualAstc.load(), (unsigned long long)t.astcDropped.load());\n"
                "      Logger::info(str::format(\"VOID_FEATURE_TRACE fillNonSolid=\", t.fillNonSolid.load(),")
        # Occlusion query pools: PowerVR's proprietary driver loses sample counts in a 16384-entry pool
        # and starts a new render (store and reload of every attachment) whenever a query uses another
        # pool than the query before it. 4096-entry pools there, and handles come from one pool until it
        # is used up instead of upstream's LIFO list over all pools: dxvk/query_pools.inc.
        write(WORK / "src/dxvk/dxvk_query_pools.inc", (ROOT / "dxvk/query_pools.inc").read_bytes())
        replace(WORK / "src/dxvk/dxvk_gpu_query.h",
                "    dxvk::mutex                     m_mutex;\n    std::vector<DxvkGpuQueryHandle> m_handles;\n    std::vector<VkQueryPool>        m_pools;\n",
                "    dxvk::mutex                     m_mutex;\n"
                "    // Free handles of each pool (parallel to m_pools), see dxvk_query_pools.inc\n"
                "    std::vector<std::vector<DxvkGpuQueryHandle>> m_handles;\n"
                "    std::vector<VkQueryPool>        m_pools;\n"
                "    size_t                          m_currentPool = 0;\n")
        replace(WORK / "src/dxvk/dxvk_gpu_query.cpp",
                "  DxvkGpuQueryHandle DxvkGpuQueryAllocator::allocQuery() {\n    std::lock_guard<dxvk::mutex> lock(m_mutex);\n\n"
                "    if (m_handles.size() == 0)\n      this->createQueryPool();\n\n    if (m_handles.size() == 0)\n      return DxvkGpuQueryHandle();\n    \n"
                "    DxvkGpuQueryHandle result = m_handles.back();\n    m_handles.pop_back();\n    return result;\n  }\n\n\n"
                "  void DxvkGpuQueryAllocator::freeQuery(DxvkGpuQueryHandle handle) {\n    std::lock_guard<dxvk::mutex> lock(m_mutex);\n"
                "    m_handles.push_back(handle);\n  }\n",
                "#include \"dxvk_query_pools.inc\"\n")
        replace(WORK / "src/dxvk/dxvk_gpu_query.cpp",
                "    m_pools.push_back(queryPool);\n\n    for (uint32_t i = 0; i < m_queryPoolSize; i++)\n      m_handles.push_back({ this, queryPool, i });\n",
                "    m_pools.push_back(queryPool);\n    m_handles.emplace_back();\n    m_handles.back().reserve(m_queryPoolSize);\n\n"
                "    for (uint32_t i = 0; i < m_queryPoolSize; i++)\n      m_handles.back().push_back({ this, queryPool, i });\n")
        replace(WORK / "src/dxvk/dxvk_gpu_query.cpp",
                "  : m_occlusion(device, VK_QUERY_TYPE_OCCLUSION,                     16384),",
                "  : m_occlusion(device, VK_QUERY_TYPE_OCCLUSION,                     occlusionQueryPoolSize(device)),")
        # Qualcomm's proprietary Adreno driver has no *_SCALED vertex buffer formats (D3D9 UBYTE4,
        # SHORT2/4, UDEC3); DXVK then drops those draws (UE3 terrain). Fetch the mandatory UINT/SINT
        # formats instead and convert in the vertex shader: dxvk/scaled_vertex_formats.inc.
        write(WORK / "src/dxvk/dxvk_scaled_vertex.h", (ROOT / "dxvk/scaled_vertex_formats.inc").read_bytes())
        write(WORK / "src/dxvk/dxvk_scaled_vertex_spirv.inc", (ROOT / "dxvk/scaled_vertex_spirv.inc").read_bytes())
        replace(WORK / "src/dxvk/dxvk_shader.h", "    uint32_t  undefinedInputs = 0;\n",
                "    uint32_t  undefinedInputs = 0;\n    uint32_t  vsUintInputs    = 0;\n    uint32_t  vsSintInputs    = 0;\n")
        replace(WORK / "src/dxvk/dxvk_shader.h", "    static void eliminateInput(\n",
                "    static void convertIntegerInput(\n            SpirvCodeBuffer&          code,\n"
                "            uint32_t                  location,\n            bool                      isSigned);\n\n"
                "    static void eliminateInput(\n")
        replace(WORK / "src/dxvk/dxvk_shader.cpp", "           && undefinedInputs == other.undefinedInputs;",
                "           && undefinedInputs == other.undefinedInputs\n"
                "           && vsUintInputs    == other.vsUintInputs\n"
                "           && vsSintInputs    == other.vsSintInputs;")
        replace(WORK / "src/dxvk/dxvk_shader.cpp", "    hash.add(undefinedInputs);\n",
                "    hash.add(undefinedInputs);\n    hash.add(vsUintInputs);\n    hash.add(vsSintInputs);\n")
        replace(WORK / "src/dxvk/dxvk_shader.cpp", "      eliminateInput(spirvCode, u);\n",
                "      eliminateInput(spirvCode, u);\n\n"
                "    // Integer fetch of SCALED vertex formats, see dxvk_scaled_vertex.h\n"
                "    for (uint32_t u : bit::BitMask(state.vsUintInputs))\n"
                "      convertIntegerInput(spirvCode, u, false);\n"
                "    for (uint32_t u : bit::BitMask(state.vsSintInputs))\n"
                "      convertIntegerInput(spirvCode, u, true);\n"
                "    if (bit::popcnt(state.vsUintInputs) > 1 || bit::popcnt(state.vsSintInputs) > 1) {\n"
                "      static std::atomic<bool> reported = { false };\n"
                "      if (!reported.exchange(true))\n"
                "        Logger::info(str::format(\"DXVK: SCALED vertex fallback: a shader converts \",\n"
                "          bit::popcnt(state.vsUintInputs), \" unsigned and \", bit::popcnt(state.vsSintInputs), \" signed inputs\"));\n"
                "    }\n")
        replace(WORK / "src/dxvk/dxvk_shader.cpp", "  void DxvkShader::eliminateInput(SpirvCodeBuffer& code, uint32_t location) {\n",
                "#include \"dxvk_scaled_vertex_spirv.inc\"\n\n  void DxvkShader::eliminateInput(SpirvCodeBuffer& code, uint32_t location) {\n")
        replace(WORK / "src/dxvk/dxvk_graphics.h",
                "    DxvkGraphicsPipelineShaderState(\n      const DxvkGraphicsPipelineShaders&    shaders,\n",
                "    DxvkGraphicsPipelineShaderState(\n      const DxvkDevice*                     device,\n      const DxvkGraphicsPipelineShaders&    shaders,\n")
        replace(WORK / "src/dxvk/dxvk_graphics.h",
                "    DxvkShaderModuleCreateInfo getCreateInfo(\n      const DxvkGraphicsPipelineShaders&    shaders,\n",
                "    DxvkShaderModuleCreateInfo getCreateInfo(\n      const DxvkDevice*                     device,\n      const DxvkGraphicsPipelineShaders&    shaders,\n")
        replace(WORK / "src/dxvk/dxvk_graphics.h", "    : shState(shaders, state),", "    : shState(device, shaders, state),")
        replace(WORK / "src/dxvk/dxvk_graphics.cpp", "#include \"dxvk_pipemanager.h\"\n",
                "#include \"dxvk_pipemanager.h\"\n#include \"dxvk_scaled_vertex.h\"\n")
        replace(WORK / "src/dxvk/dxvk_graphics.cpp", "        attr.format = state.ilAttributes[i].format();\n",
                "        uint32_t conversion = 0;\n"
                "        attr.format = scaledVertexFetchFormat(device, state.ilAttributes[i].format(), &conversion);\n")
        replace(WORK / "src/dxvk/dxvk_graphics.cpp",
                "  DxvkGraphicsPipelineShaderState::DxvkGraphicsPipelineShaderState(\n    const DxvkGraphicsPipelineShaders&    shaders,\n    const DxvkGraphicsPipelineStateInfo&  state)\n"
                "  : vsInfo  (getCreateInfo(shaders, shaders.vs, state)),\n    tcsInfo (getCreateInfo(shaders, shaders.tcs, state)),\n"
                "    tesInfo (getCreateInfo(shaders, shaders.tes, state)),\n    gsInfo  (getCreateInfo(shaders, shaders.gs, state)),\n"
                "    fsInfo  (getCreateInfo(shaders, shaders.fs, state)) {",
                "  DxvkGraphicsPipelineShaderState::DxvkGraphicsPipelineShaderState(\n    const DxvkDevice*                     device,\n"
                "    const DxvkGraphicsPipelineShaders&    shaders,\n    const DxvkGraphicsPipelineStateInfo&  state)\n"
                "  : vsInfo  (getCreateInfo(device, shaders, shaders.vs, state)),\n    tcsInfo (getCreateInfo(device, shaders, shaders.tcs, state)),\n"
                "    tesInfo (getCreateInfo(device, shaders, shaders.tes, state)),\n    gsInfo  (getCreateInfo(device, shaders, shaders.gs, state)),\n"
                "    fsInfo  (getCreateInfo(device, shaders, shaders.fs, state)) {")
        replace(WORK / "src/dxvk/dxvk_graphics.cpp",
                "  DxvkShaderModuleCreateInfo DxvkGraphicsPipelineShaderState::getCreateInfo(\n    const DxvkGraphicsPipelineShaders&    shaders,\n",
                "  DxvkShaderModuleCreateInfo DxvkGraphicsPipelineShaderState::getCreateInfo(\n    const DxvkDevice*                     device,\n    const DxvkGraphicsPipelineShaders&    shaders,\n")
        replace(WORK / "src/dxvk/dxvk_graphics.cpp",
                "      for (uint32_t i = 0; i < state.il.attributeCount(); i++)\n        providedInputs |= 1u << state.ilAttributes[i].location();\n",
                "      for (uint32_t i = 0; i < state.il.attributeCount(); i++) {\n"
                "        uint32_t location = state.ilAttributes[i].location();\n"
                "        uint32_t conversion = 0;\n"
                "        providedInputs |= 1u << location;\n"
                "        if (consumedInputs & (1u << location)) {\n"
                "          scaledVertexFetchFormat(device, state.ilAttributes[i].format(), &conversion);\n"
                "          if (conversion == 1) info.vsUintInputs |= 1u << location;\n"
                "          if (conversion == 2) info.vsSintInputs |= 1u << location;\n"
                "        }\n"
                "      }\n")
        # Base (GPL fast-link) pipelines use the unpatched vertex shader library.
        replace(WORK / "src/dxvk/dxvk_graphics.cpp",
                "    if (m_shaders.tcs != nullptr) {\n      // If tessellation shaders are present, the input patch\n",
                "    for (uint32_t i = 0; i < state.il.attributeCount(); i++) {\n"
                "      uint32_t conversion = 0;\n"
                "      if (m_shaders.vs->info().inputMask & (1u << state.ilAttributes[i].location()))\n"
                "        scaledVertexFetchFormat(m_device, state.ilAttributes[i].format(), &conversion);\n"
                "      if (conversion)\n        return false;\n    }\n\n"
                "    if (m_shaders.tcs != nullptr) {\n      // If tessellation shaders are present, the input patch\n")
        replace(WORK / "src/dxvk/dxvk_graphics.cpp",
                "      DxvkFormatFeatures formatInfo = m_device->getFormatFeatures(attribute.format());\n",
                "      uint32_t conversion = 0;\n"
                "      DxvkFormatFeatures formatInfo = m_device->getFormatFeatures(\n"
                "        scaledVertexFetchFormat(m_device, attribute.format(), &conversion));\n")
        # Persistent VkPipelineCache shared by all pipeline creation: dxvk/pipeline_cache.inc.
        write(WORK / "src/dxvk/dxvk_pipecache_file.h", (ROOT / "dxvk/pipeline_cache.inc").read_bytes())
        replace(WORK / "src/dxvk/dxvk_device.h", "#include \"dxvk_options.h\"\n",
                "#include \"dxvk_options.h\"\n#include \"dxvk_pipecache_file.h\"\n")
        replace(WORK / "src/dxvk/dxvk_device.h", "    DxvkObjects                 m_objects;\n",
                "    DxvkPipelineCacheFile       m_pipelineCache;\n    DxvkObjects                 m_objects;\n")
        replace(WORK / "src/dxvk/dxvk_device.h", "    const DxvkDeviceFeatures& features() const {\n",
                "    /**\n     * \\brief Pipeline cache for one pipeline creation call\n     */\n"
                "    VkPipelineCache usePipelineCache() const {\n      return m_pipelineCache.use();\n    }\n\n"
                "    const DxvkDeviceFeatures& features() const {\n")
        replace(WORK / "src/dxvk/dxvk_device.cpp", "    m_perfHints         (getPerfHints()),\n",
                "    m_perfHints         (getPerfHints()),\n    m_pipelineCache     (vkd, adapter->devicePropertiesExt()),\n")
        replace_all(WORK / "src/dxvk/dxvk_graphics.cpp", "vk->vkCreateGraphicsPipelines(vk->device(),\n      VK_NULL_HANDLE,",
                    "vk->vkCreateGraphicsPipelines(vk->device(),\n      m_device->usePipelineCache(),", 2)
        replace_all(WORK / "src/dxvk/dxvk_graphics.cpp", "vk->vkCreateGraphicsPipelines(vk->device(), VK_NULL_HANDLE,",
                    "vk->vkCreateGraphicsPipelines(vk->device(), m_device->usePipelineCache(),", 2)
        replace_all(WORK / "src/dxvk/dxvk_shader.cpp", "vk->vkCreateGraphicsPipelines(vk->device(), VK_NULL_HANDLE,",
                    "vk->vkCreateGraphicsPipelines(vk->device(), m_device->usePipelineCache(),", 2)
        replace_all(WORK / "src/dxvk/dxvk_shader.cpp", "vk->vkCreateComputePipelines(vk->device(), VK_NULL_HANDLE,",
                    "vk->vkCreateComputePipelines(vk->device(), m_device->usePipelineCache(),", 1)
        replace_all(WORK / "src/dxvk/dxvk_compute.cpp", "vk->vkCreateComputePipelines(vk->device(),\n          VK_NULL_HANDLE,",
                    "vk->vkCreateComputePipelines(vk->device(),\n          m_device->usePipelineCache(),", 1)
        replace(WORK / "src/util/thread.h", "namespace dxvk {", "#if defined(__ANDROID__)\nextern \"C\" void void_dxvk_native_worker_enter();\n#endif\n\nnamespace dxvk {")
        replace(WORK / "src/util/thread.h", "  class thread : public std::thread {\n  public:\n    using std::thread::thread;", """  class thread : public std::thread {
  public:
#if defined(__ANDROID__)
    thread() = default;
    thread(thread&&) noexcept = default;
    thread& operator = (thread&&) noexcept = default;
    template<typename Function>
    explicit thread(Function&& function)
    : std::thread([proc = std::forward<Function>(function)]() mutable {
        void_dxvk_native_worker_enter();
        proc();
      }) { }
#else
    using std::thread::thread;
#endif""")
        replace(WORK / "src/dxvk/dxvk_presenter.cpp", "namespace dxvk {", "#if defined(__ANDROID__)\nextern \"C\" void void_dxvk_native_present_notify(const void*, uint64_t, int32_t);\n#endif\nnamespace dxvk {")
        replace(WORK / "src/dxvk/dxvk_presenter.cpp", "  Presenter::~Presenter() {\n", "  Presenter::~Presenter() {\n#if defined(__ANDROID__)\n    void_dxvk_native_present_notify(this, 0, VK_NOT_READY);\n#endif\n")
        replace(WORK / "src/dxvk/dxvk_presenter.cpp", "    // Try to acquire next image already", "#if defined(__ANDROID__)\n    if (frameId) void_dxvk_native_present_notify(this, frameId, status);\n#endif\n\n    // Try to acquire next image already")
        replace(WORK / "src/d3d9/d3d9_swapchain.cpp", "    if (status != VK_SUCCESS)\n      RecreateSwapChain();\n  }\n\n  void D3D9SwapChainEx::RecreateSwapChain()", "#if defined(DXVK_WSI_ANDROID)\n    if (status != VK_SUCCESS && status != VK_SUBOPTIMAL_KHR)\n#else\n    if (status != VK_SUCCESS)\n#endif\n      RecreateSwapChain();\n  }\n\n  void D3D9SwapChainEx::RecreateSwapChain()")
        # Compare only final composed bytes; restoring a pristine shared header
        # before patching would unnecessarily invalidate every native DXVK TU.
        for path, data in pristine.items():
            write(path, OVERLAY_TEXT.get(path, data))
        cross = OUT / "aarch64-android.ini"
        # Keep the builder's home folder out of the binary (NDK header paths in libc++ assertions).
        prefix_map = f"-ffile-prefix-map={Path.home().as_posix()}=C:/Users/builder"
        write(cross, f"""[binaries]
c = ['{LLVM.as_posix()}/clang.exe', '--target=aarch64-linux-android29']
cpp = ['{LLVM.as_posix()}/clang++.exe', '--target=aarch64-linux-android29']
ar = '{LLVM.as_posix()}/llvm-ar.exe'
strip = '{LLVM.as_posix()}/llvm-strip.exe'
[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'armv8-a'
endian = 'little'
[built-in options]
c_args = ['-march=armv8.2-a', '-fPIC', '{prefix_map}']
cpp_args = ['-march=armv8.2-a', '-fPIC', '{prefix_map}']
""")
        # The host tools are used in place; no project or system installation is changed.
        host_tools = args.host_tools.resolve()
        env = os.environ.copy()
        env["PYTHONPATH"] = str(host_tools / "python")
        # vcs_tag runs git describe in the source copy; stop it from finding this project's
        # repository so the version stays DXVK's own (meson project version fallback).
        env["GIT_CEILING_DIRECTORIES"] = str(WORK.parent)
        ninja = local_paths.ninja()
        env["PATH"] = os.pathsep.join([str(host_tools / "glslang/bin"), str(ninja.parent), local_paths.git_usr_bin(), env["PATH"]])
        if not (OUT / "build.ninja").exists():
            run([sys.executable, "-m", "mesonbuild.mesonmain", "setup", OUT, WORK, "--cross-file", cross, "--buildtype", "release",
                 "-Denable_dxgi=false", "-Denable_d3d11=false", "-Denable_d3d10=false", "-Denable_d3d9=true", "-Denable_d3d8=false"], env=env)
        run([ninja, "-C", OUT, "-j", args.jobs], env=env)
        write(OUT / "libdxvk_d3d9.so", (OUT / "src/d3d9/libdxvk_d3d9.so").read_bytes())
    # Bridge compilation is independent of the large static game compilation.
    bridge = ROOT / "dxvk/bridge.cpp"
    if bridge.exists():
        import generate_dxvk_bridge
        generate_dxvk_bridge.main()
        includes = [SOURCE / "include/native/windows", SOURCE / "include/native/directx", SOURCE / "include/vulkan/include", OUT]
        command = [LLVM / "clang++.exe", "--target=aarch64-linux-android29", "-march=armv8.2-a", "-std=c++17", "-O2", "-fPIC", "-Wall", "-Wextra", "-Wno-extern-c-compat", "-Wno-missing-field-initializers"]
        for path in includes:
            command.extend(["-I", path])
        run([*command, "-c", bridge, "-o", OUT / "bridge.o"])
        run([LLVM / "llvm-ar.exe", "rcs", OUT / "libport_dxvk.a", OUT / "bridge.o"])
    write(OUT / "libc++_shared.so", (NDK / "toolchains/llvm/prebuilt/windows-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so").read_bytes())
    outputs = [p for p in [OUT / "libdxvk_d3d9.so", OUT / "libport_dxvk.a", OUT / "libc++_shared.so"] if p.exists()]
    receipt = {"upstream": "https://github.com/doitsujin/dxvk", "revision": REVISION, "target": "aarch64-linux-android29", "ndk": "27.2.12479018",
               "build_tool_sha256": sha(Path(__file__)), "compiler_sha256": sha(LLVM / "clang++.exe"), "wsi_sha256": sha(ROOT / "dxvk/wsi_android.cpp"),
               "worker_entry_callback_abi": 2, "mali_compat": mali_compat,
               "outputs": [{"path": str(p.relative_to(ROOT)), "bytes": p.stat().st_size, "sha256": sha(p)} for p in outputs], "game_rendered": False}
    write(OUT / "build-receipt.json", json.dumps(receipt, indent=2) + "\n")

if __name__ == "__main__":
    main()
