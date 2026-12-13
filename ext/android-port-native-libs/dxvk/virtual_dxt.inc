#pragma once
// CPU DXT1/3/5 decode for virtualized textures on drivers without BC formats.
// The D3D9-visible staging layout stays BC; only the uploaded image differs.
#include <cstdint>
#include <cstring>

namespace dxvk {

  inline void virtualDxtRgb565(uint16_t c, uint8_t out[3]) {
    uint32_t r = (c >> 11) & 31, g = (c >> 5) & 63, b = c & 31;
    out[0] = uint8_t((r << 3) | (r >> 2));
    out[1] = uint8_t((g << 2) | (g >> 4));
    out[2] = uint8_t((b << 3) | (b >> 2));
  }

  inline void virtualDxtColorBlock(const uint8_t* block, bool forceFour, uint8_t out[16][4]) {
    uint16_t c0 = uint16_t(block[0] | (block[1] << 8));
    uint16_t c1 = uint16_t(block[2] | (block[3] << 8));
    uint32_t bits = uint32_t(block[4]) | (uint32_t(block[5]) << 8) | (uint32_t(block[6]) << 16) | (uint32_t(block[7]) << 24);
    uint8_t pal[4][4];
    virtualDxtRgb565(c0, pal[0]);
    virtualDxtRgb565(c1, pal[1]);
    pal[0][3] = pal[1][3] = 255;
    if (c0 > c1 || forceFour) {
      for (int k = 0; k < 3; ++k) {
        pal[2][k] = uint8_t((2 * pal[0][k] + pal[1][k] + 1) / 3);
        pal[3][k] = uint8_t((pal[0][k] + 2 * pal[1][k] + 1) / 3);
      }
      pal[2][3] = pal[3][3] = 255;
    } else {
      for (int k = 0; k < 3; ++k) pal[2][k] = uint8_t((pal[0][k] + pal[1][k]) / 2);
      pal[2][3] = 255;
      pal[3][0] = pal[3][1] = pal[3][2] = pal[3][3] = 0;
    }
    for (int i = 0; i < 16; ++i) std::memcpy(out[i], pal[(bits >> (2 * i)) & 3], 4);
  }

  inline void virtualDxtAlphaBlock(const uint8_t* block, uint8_t out[16]) {
    uint8_t a0 = block[0], a1 = block[1];
    uint64_t bits = 0;
    for (int i = 0; i < 6; ++i) bits |= uint64_t(block[2 + i]) << (8 * i);
    uint8_t pal[8];
    pal[0] = a0; pal[1] = a1;
    if (a0 > a1) {
      for (int i = 1; i < 7; ++i) pal[1 + i] = uint8_t(((7 - i) * a0 + i * a1 + 3) / 7);
    } else {
      for (int i = 1; i < 5; ++i) pal[1 + i] = uint8_t(((5 - i) * a0 + i * a1 + 2) / 5);
      pal[6] = 0; pal[7] = 255;
    }
    for (int i = 0; i < 16; ++i) out[i] = pal[(bits >> (3 * i)) & 7];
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
        uint8_t texels[16][4];
        if (dxtKind == 1) {
          virtualDxtColorBlock(block, false, texels);
        } else if (dxtKind == 3) {
          virtualDxtColorBlock(block + 8, true, texels);
          for (int i = 0; i < 16; ++i) {
            uint8_t nib = uint8_t((block[i / 2] >> (4 * (i & 1))) & 15);
            texels[i][3] = uint8_t(nib * 17);
          }
        } else {
          uint8_t alpha[16];
          virtualDxtColorBlock(block + 8, true, texels);
          virtualDxtAlphaBlock(block, alpha);
          for (int i = 0; i < 16; ++i) texels[i][3] = alpha[i];
        }
        for (uint32_t y = 0; y < 4; ++y) {
          int32_t ry = by * 4 + int32_t(y) - originY;
          if (ry < 0 || uint32_t(ry) >= regionHeight) continue;
          for (uint32_t x = 0; x < 4; ++x) {
            int32_t rx = bx * 4 + int32_t(x) - originX;
            if (rx < 0 || uint32_t(rx) >= regionWidth) continue;
            std::memcpy(dst + (size_t(ry) * regionWidth + uint32_t(rx)) * 4, texels[y * 4 + x], 4);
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
