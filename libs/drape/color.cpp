#include "drape/color.hpp"

#include <algorithm>
#include <cmath>
#include <sstream>

namespace dp
{

std::string DebugPrint(Color const & c)
{
  // std::format uses std::to_chars that requires iOS 16.3.
  std::ostringstream oss;
  oss << "[R = " << static_cast<uint32_t>(c.GetRed()) << ", G = " << static_cast<uint32_t>(c.GetGreen())
      << ", B = " << static_cast<uint32_t>(c.GetBlue()) << ", A = " << static_cast<uint32_t>(c.GetAlpha()) << "]";
  return oss.str();
}

bool HSL::AdjustLightness(bool isLightTheme)
{
  // Possible alternatives:
  // Inverse: l = 1.0f - l;
  // Also reduce saturaton: s = std::max(0, s - 0.1f);

  if (isLightTheme && l > 0.8f)
  {
    l = 0.2f;
    return true;
  }
  else if (!isLightTheme && l < 0.2f)
  {
    l = 0.8f;
    return true;
  }

  return false;
}

HSL Color2HSL(Color c)
{
  float const r = c.GetRedF();
  float const g = c.GetGreenF();
  float const b = c.GetBlueF();

  float const max = std::max({r, g, b});
  float const min = std::min({r, g, b});
  float const d = max - min;

  HSL hsl;
  hsl.l = (max + min) / 2.0f;

  if (d == 0)
    hsl.h = hsl.s = 0;  // gray
  else
  {
    hsl.s = hsl.l > 0.5f ? d / (2.0f - max - min) : d / (max + min);

    if (max == r)
      hsl.h = (g - b) / d + (g < b ? 6.0f : 0.0f);
    else if (max == g)
      hsl.h = (b - r) / d + 2.0f;
    else
      hsl.h = (r - g) / d + 4.0f;

    hsl.h *= 60.0f;
  }

  return hsl;
}

float hue2rgb(float p, float q, float t)
{
  if (t < 0.0f)
    t += 1.0f;
  if (t > 1.0f)
    t -= 1.0f;
  if (t < 1.0f / 6.0f)
    return p + (q - p) * 6.0f * t;
  if (t < 1.0f / 2.0f)
    return q;
  if (t < 2.0f / 3.0f)
    return p + (q - p) * (2.0f / 3.0f - t) * 6.0f;
  return p;
}

Color HSL2Color(HSL const & hsl)
{
  float const h = hsl.h / 360.0f;

  if (hsl.s == 0)
    return Color::FromFloat(hsl.l, hsl.l, hsl.l);  // gray
  else
  {
    float q = hsl.l < 0.5f ? hsl.l * (1.0f + hsl.s) : hsl.l + hsl.s - hsl.l * hsl.s;
    float p = 2.0f * hsl.l - q;
    return Color::FromFloat(hue2rgb(p, q, h + 1.0f / 3.0f), hue2rgb(p, q, h), hue2rgb(p, q, h - 1.0f / 3.0f));
  }
}

MapColorAdjustment::MapColorAdjustment(float saturation, float brightness, float contrast)
  : m_saturation(math::is_finite(saturation) ? std::clamp(saturation, 0.5f, 2.5f) : 1.0f)
  , m_brightness(math::is_finite(brightness) ? std::clamp(brightness, -0.3f, 0.3f) : 0.0f)
  , m_contrast(math::is_finite(contrast) ? std::clamp(contrast, 0.7f, 1.6f) : 1.0f)
{
  if (std::abs(m_saturation - 1) < 0.001f && std::abs(m_brightness) < 0.001f && std::abs(m_contrast - 1) < 0.001f)
    *this = {};
}

Color MapColorAdjustment::Apply(Color color) const
{
  if (m_saturation == 1 && m_brightness == 0 && m_contrast == 1)
    return color;

  // Match MapColorAdjust.adjust. Keep the night canvas and its natural-land fill dark even at +0.3.
  float const pivot = m_nightBackground ? 0.05f : 0.95f;
  float const brightness = color == m_nightBackground ? std::min(m_brightness, 0.0f) : m_brightness;
  float const keep = 1.0f - std::abs(brightness);
  float const gain = m_contrast * keep;
  float const shift = pivot * (1.0f - m_contrast) * keep + std::max(brightness, 0.0f);

  auto const hsl = Color2HSL(color);
  float const s = std::min(hsl.s * m_saturation, 1.0f);
  float const l = std::clamp(hsl.l * gain + shift, 0.0f, 1.0f);
  float const q = l < 0.5f ? l * (1.0f + s) : l + s - l * s;
  float const p = 2.0f * l - q;
  auto const channel = [=](float offset)
  {
    float const value = hue2rgb(p, q, hsl.h / 360.0f + offset);
    return static_cast<uint8_t>(std::lround(std::clamp(value, 0.0f, 1.0f) * 255.0f));
  };
  return {channel(1.0f / 3), channel(0), channel(-1.0f / 3), color.GetAlpha()};
}

}  // namespace dp
