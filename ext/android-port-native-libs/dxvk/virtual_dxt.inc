#pragma once
// CPU DXT1/3/5 decode for virtualized textures on drivers without BC formats.
// The D3D9-visible staging layout stays BC; only the uploaded image differs.
#include <cstdint>
#include <cstring>

namespace dxvk {

  inline uint32_t virtualDxtRgb565Pack(uint16_t c) {
    uint32_t r = (c >> 11) & 31u, g = (c >> 5) & 63u, b = c & 31u;
    r = (r << 3) | (r >> 2);
    g = (g << 2) | (g >> 4);
    b = (b << 3) | (b >> 2);
    return r | (g << 8) | (b << 16) | 0xFF000000u;
  }

  inline void virtualDxtBuildPalette(const uint8_t* block, bool forceFour, uint32_t pal[4]) {
    uint16_t c0 = uint16_t(block[0] | (block[1] << 8));
    uint16_t c1 = uint16_t(block[2] | (block[3] << 8));
    uint32_t r0 = (c0 >> 11) & 31u, g0 = (c0 >> 5) & 63u, b0 = c0 & 31u;
    r0 = (r0 << 3) | (r0 >> 2); g0 = (g0 << 2) | (g0 >> 4); b0 = (b0 << 3) | (b0 >> 2);
    uint32_t r1 = (c1 >> 11) & 31u, g1 = (c1 >> 5) & 63u, b1 = c1 & 31u;
    r1 = (r1 << 3) | (r1 >> 2); g1 = (g1 << 2) | (g1 >> 4); b1 = (b1 << 3) | (b1 >> 2);
    pal[0] = r0 | (g0 << 8) | (b0 << 16) | 0xFF000000u;
    pal[1] = r1 | (g1 << 8) | (b1 << 16) | 0xFF000000u;
    if (c0 > c1 || forceFour) {
      // Exact integer /3 for 0..766 via (x * 21846) >> 16
      uint32_t r2 = ((2u * r0 + r1 + 1u) * 21846u) >> 16;
      uint32_t g2 = ((2u * g0 + g1 + 1u) * 21846u) >> 16;
      uint32_t b2 = ((2u * b0 + b1 + 1u) * 21846u) >> 16;
      uint32_t r3 = ((r0 + 2u * r1 + 1u) * 21846u) >> 16;
      uint32_t g3 = ((g0 + 2u * g1 + 1u) * 21846u) >> 16;
      uint32_t b3 = ((b0 + 2u * b1 + 1u) * 21846u) >> 16;
      pal[2] = r2 | (g2 << 8) | (b2 << 16) | 0xFF000000u;
      pal[3] = r3 | (g3 << 8) | (b3 << 16) | 0xFF000000u;
    } else {
      uint32_t r2 = (r0 + r1) >> 1;
      uint32_t g2 = (g0 + g1) >> 1;
      uint32_t b2 = (b0 + b1) >> 1;
      pal[2] = r2 | (g2 << 8) | (b2 << 16) | 0xFF000000u;
      pal[3] = 0u;
    }
  }

  inline void virtualDxtColorBlock(const uint8_t* block, bool forceFour, uint32_t out[16]) {
    uint32_t pal[4];
    virtualDxtBuildPalette(block, forceFour, pal);
    uint32_t bits;
    std::memcpy(&bits, block + 4, 4);
    for (int i = 0; i < 16; ++i) {
      out[i] = pal[bits & 3u];
      bits >>= 2;
    }
  }

  inline void virtualDxtAlphaBlock(const uint8_t* block, uint8_t out[16]) {
    uint32_t a0 = block[0], a1 = block[1];
    uint64_t bits = uint64_t(block[2]) | (uint64_t(block[3]) << 8) | (uint64_t(block[4]) << 16) |
                    (uint64_t(block[5]) << 24) | (uint64_t(block[6]) << 32) | (uint64_t(block[7]) << 40);
    uint8_t pal[8];
    pal[0] = uint8_t(a0); pal[1] = uint8_t(a1);
    if (a0 > a1) {
      for (uint32_t i = 1; i < 7; ++i) pal[1 + i] = uint8_t((((7u - i) * a0 + i * a1 + 3u) * 9363u) >> 16);
    } else {
      for (uint32_t i = 1; i < 5; ++i) pal[1 + i] = uint8_t((((5u - i) * a0 + i * a1 + 2u) * 13108u) >> 16);
      pal[6] = 0; pal[7] = 255;
    }
    for (int i = 0; i < 16; ++i) {
      out[i] = pal[bits & 7u];
      bits >>= 3;
    }
  }

  // dxtKind is 1, 3 or 5. Decodes the texel region starting at
  // (originX, originY) in the source level into tight RGBA8 rows.
  inline void decodeVirtualDxtRegion(
          int           dxtKind,
    const uint8_t*      src,
          uint32_t      srcPitchBytes,
          int32_t       originX,
          int32_t       originY,
          uint32_t      regionWidth,
          uint32_t      regionHeight,
          uint8_t*      dst) {
    const uint32_t blockBytes = dxtKind == 1 ? 8 : 16;
    if (originX == 0 && originY == 0 && (regionWidth & 3u) == 0 && (regionHeight & 3u) == 0) {
      const uint32_t blocksX = regionWidth >> 2;
      const uint32_t blocksY = regionHeight >> 2;
      uint32_t* dst32 = reinterpret_cast<uint32_t*>(dst);
      for (uint32_t by = 0; by < blocksY; ++by) {
        const uint8_t* row = src + size_t(by) * srcPitchBytes;
        uint32_t* drow0 = dst32 + size_t(by * 4u) * regionWidth;
        uint32_t* drow1 = drow0 + regionWidth;
        uint32_t* drow2 = drow1 + regionWidth;
        uint32_t* drow3 = drow2 + regionWidth;
        for (uint32_t bx = 0; bx < blocksX; ++bx) {
          const uint8_t* block = row + size_t(bx) * blockBytes;
          uint32_t pal[4];
          uint32_t bits;
          uint32_t* r0 = drow0 + bx * 4u;
          uint32_t* r1 = drow1 + bx * 4u;
          uint32_t* r2 = drow2 + bx * 4u;
          uint32_t* r3 = drow3 + bx * 4u;
          if (dxtKind == 1) {
            virtualDxtBuildPalette(block, false, pal);
            std::memcpy(&bits, block + 4, 4);
            r0[0] = pal[bits & 3u]; r0[1] = pal[(bits >> 2) & 3u]; r0[2] = pal[(bits >> 4) & 3u]; r0[3] = pal[(bits >> 6) & 3u];
            r1[0] = pal[(bits >> 8) & 3u]; r1[1] = pal[(bits >> 10) & 3u]; r1[2] = pal[(bits >> 12) & 3u]; r1[3] = pal[(bits >> 14) & 3u];
            r2[0] = pal[(bits >> 16) & 3u]; r2[1] = pal[(bits >> 18) & 3u]; r2[2] = pal[(bits >> 20) & 3u]; r2[3] = pal[(bits >> 22) & 3u];
            r3[0] = pal[(bits >> 24) & 3u]; r3[1] = pal[(bits >> 26) & 3u]; r3[2] = pal[(bits >> 28) & 3u]; r3[3] = pal[(bits >> 30) & 3u];
          } else if (dxtKind == 3) {
            virtualDxtBuildPalette(block + 8, true, pal);
            for (int k = 0; k < 4; ++k) pal[k] &= 0x00FFFFFFu;
            std::memcpy(&bits, block + 12, 4);
            uint64_t abits;
            std::memcpy(&abits, block, 8);
            uint32_t* rows[4] = { r0, r1, r2, r3 };
            for (int y = 0; y < 4; ++y) {
              for (int x = 0; x < 4; ++x) {
                uint32_t a = uint32_t(abits & 15u) * 17u;
                rows[y][x] = pal[bits & 3u] | (a << 24);
                bits >>= 2;
                abits >>= 4;
              }
            }
          } else {
            uint8_t alpha[16];
            virtualDxtBuildPalette(block + 8, true, pal);
            for (int k = 0; k < 4; ++k) pal[k] &= 0x00FFFFFFu;
            virtualDxtAlphaBlock(block, alpha);
            std::memcpy(&bits, block + 12, 4);
            r0[0] = pal[bits & 3u] | (uint32_t(alpha[0]) << 24);
            r0[1] = pal[(bits >> 2) & 3u] | (uint32_t(alpha[1]) << 24);
            r0[2] = pal[(bits >> 4) & 3u] | (uint32_t(alpha[2]) << 24);
            r0[3] = pal[(bits >> 6) & 3u] | (uint32_t(alpha[3]) << 24);
            r1[0] = pal[(bits >> 8) & 3u] | (uint32_t(alpha[4]) << 24);
            r1[1] = pal[(bits >> 10) & 3u] | (uint32_t(alpha[5]) << 24);
            r1[2] = pal[(bits >> 12) & 3u] | (uint32_t(alpha[6]) << 24);
            r1[3] = pal[(bits >> 14) & 3u] | (uint32_t(alpha[7]) << 24);
            r2[0] = pal[(bits >> 16) & 3u] | (uint32_t(alpha[8]) << 24);
            r2[1] = pal[(bits >> 18) & 3u] | (uint32_t(alpha[9]) << 24);
            r2[2] = pal[(bits >> 20) & 3u] | (uint32_t(alpha[10]) << 24);
            r2[3] = pal[(bits >> 22) & 3u] | (uint32_t(alpha[11]) << 24);
            r3[0] = pal[(bits >> 24) & 3u] | (uint32_t(alpha[12]) << 24);
            r3[1] = pal[(bits >> 26) & 3u] | (uint32_t(alpha[13]) << 24);
            r3[2] = pal[(bits >> 28) & 3u] | (uint32_t(alpha[14]) << 24);
            r3[3] = pal[(bits >> 30) & 3u] | (uint32_t(alpha[15]) << 24);
          }
        }
      }
      return;
    }

    const int32_t blockX0 = originX >= 0 ? originX / 4 : -((-originX + 3) / 4);
    const int32_t blockY0 = originY >= 0 ? originY / 4 : -((-originY + 3) / 4);
    const int32_t blockX1 = (originX + int32_t(regionWidth) + 3) / 4;
    const int32_t blockY1 = (originY + int32_t(regionHeight) + 3) / 4;

    for (int32_t by = blockY0; by < blockY1; ++by) {
      if (by < 0) continue;
      const uint8_t* row = src + size_t(by) * srcPitchBytes;
      for (int32_t bx = blockX0; bx < blockX1; ++bx) {
        if (bx < 0) continue;
        const uint8_t* block = row + size_t(bx) * blockBytes;
        uint32_t texels[16];
        if (dxtKind == 1) {
          virtualDxtColorBlock(block, false, texels);
        } else if (dxtKind == 3) {
          virtualDxtColorBlock(block + 8, true, texels);
          for (int i = 0; i < 16; ++i) {
            uint32_t nib = uint32_t((block[i / 2] >> (4 * (i & 1))) & 15) * 17u;
            texels[i] = (texels[i] & 0x00FFFFFFu) | (nib << 24);
          }
        } else {
          uint8_t alpha[16];
          virtualDxtColorBlock(block + 8, true, texels);
          virtualDxtAlphaBlock(block, alpha);
          for (int i = 0; i < 16; ++i) texels[i] = (texels[i] & 0x00FFFFFFu) | (uint32_t(alpha[i]) << 24);
        }
        for (uint32_t y = 0; y < 4; ++y) {
          int32_t ry = by * 4 + int32_t(y) - originY;
          if (ry < 0 || uint32_t(ry) >= regionHeight) continue;
          for (uint32_t x = 0; x < 4; ++x) {
            int32_t rx = bx * 4 + int32_t(x) - originX;
            if (rx < 0 || uint32_t(rx) >= regionWidth) continue;
            std::memcpy(dst + (size_t(ry) * regionWidth + uint32_t(rx)) * 4, &texels[y * 4 + x], 4);
          }
        }
      }
    }
  }

  // Sidecar lookup provided by the host through the WSI callbacks (v3).
  // Layout must match the host and bridge definitions exactly.
  struct VoidDxvkTextureHit {
    uint32_t vkFormat;
    uint32_t vkFormatSrgb;
    uint32_t width;
    uint32_t height;
    uint32_t size;
    const uint8_t* data;
  };

  extern "C" int void_dxvk_native_texture_lookup(
          uint32_t      d3dFormat,
          uint32_t      width,
          uint32_t      height,
    const uint8_t*      dxtData,
          uint32_t      dxtBytes,
          VoidDxvkTextureHit* out);

}
