#include "testing/testing.hpp"

#include "drape/color.hpp"

using namespace dp;

UNIT_TEST(Color_HSL)
{
  {
    Color const black = Color::Black();
    HSL hsl = Color2HSL(black);
    TEST(hsl.IsDark(), ());
    TEST_EQUAL(HSL2Color(hsl), black, ());

    TEST(hsl.AdjustLightness(false), ());
    TEST_EQUAL(HSL2Color(hsl), Color(204, 204, 204), ());
  }

  {
    Color const white = Color::White();
    HSL hsl = Color2HSL(white);
    TEST(!hsl.IsDark(), ());
    TEST_EQUAL(HSL2Color(hsl), white, ());

    TEST(hsl.AdjustLightness(true), ());
    TEST_EQUAL(HSL2Color(hsl), Color(51, 51, 51), ());
  }
}

UNIT_TEST(MapColorAdjustment_NeutralAndLimits)
{
  Color const color(17, 93, 229, 41);
  TEST_EQUAL(MapColorAdjustment().Apply(color), color, ());
  TEST_EQUAL(MapColorAdjustment(1.0001f, 0.0001f, 0.9999f).Apply(color), color, ());
  TEST_EQUAL(MapColorAdjustment(math::Nan(), math::Infinity(), -math::Infinity()).Apply(color), color, ());
  TEST(MapColorAdjustment(-1, -1, -1) == MapColorAdjustment(0.5f, -0.3f, 0.7f), ());
  TEST(MapColorAdjustment(10, 10, 10) == MapColorAdjustment(2.5f, 0.3f, 1.6f), ());
}

UNIT_TEST(MapColorAdjustment_SaturationAndBrightness)
{
  Color const color(150, 100, 50, 37);
  TEST_EQUAL(MapColorAdjustment(0.5f, 0, 1).Apply(color), Color(125, 100, 75, 37), ());
  TEST_EQUAL(MapColorAdjustment(2.5f, 0, 1).Apply(color), Color(200, 100, 0, 37), ());
  TEST_EQUAL(MapColorAdjustment(1, -0.2f, 1).Apply(color), Color(120, 80, 40, 37), ());

  MapColorAdjustment const brighter(1, 0.3f, 1);
  TEST_EQUAL(brighter.Apply(Color(230, 230, 230)), Color(238, 238, 238), ());
  TEST_EQUAL(brighter.Apply(Color(250, 250, 250)), Color(252, 252, 252), ());
  TEST_EQUAL(brighter.Apply(Color::White()), Color::White(), ());
}

UNIT_TEST(MapColorAdjustment_StyleAndNightBackground)
{
  MapColorAdjustment adjustment(1, 0, 1.6f);
  TEST_EQUAL(adjustment.Apply(Color(200, 200, 200)), Color(175, 175, 175), ());
  Color const background(5, 5, 5);
  adjustment.m_nightBackground = background;
  TEST_EQUAL(adjustment.Apply(Color(50, 50, 50)), Color(72, 72, 72), ());
  TEST_EQUAL(adjustment.Apply(background), Color(0, 0, 0), ());

  adjustment = MapColorAdjustment(1, 0.3f, 1);
  adjustment.m_nightBackground = background;
  TEST_EQUAL(adjustment.Apply(background), background, ());
  TEST_EQUAL(adjustment.Apply(Color(50, 50, 50)), Color(112, 112, 112), ());
}
