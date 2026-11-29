package io.github.gprot42.trupost.core.designsystem

/**
 * Screen sizes the screenshot tests render at, as Robolectric qualifiers. They span what people use: the
 * narrowest common phones (360dp: Redmi, OPPO, vivo and Tecno budget models), the usual 384-412dp (Galaxy A and S,
 * Pixel), an unfolded foldable (Galaxy Z Fold), tablets both ways round, and a phone on its side.
 */
object ScreenSizes {
    const val SMALL_PHONE = "w360dp-h800dp-port-xhdpi"
    const val FOLDABLE_OPEN = "w749dp-h832dp-port-xhdpi"
    const val TABLET_LANDSCAPE = "w1280dp-h800dp-land-xhdpi"
    const val TABLET_PORTRAIT = "w800dp-h1280dp-port-xhdpi"
    const val PHONE_LANDSCAPE = "w923dp-h411dp-land-xxhdpi"
}
